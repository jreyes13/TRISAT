using System.Security.Cryptography;
using Trisat.Core.Models;
using Trisat.Core.Parsers;
using Trisat.Core.Services;

namespace Trisat.Core.Engines;

/// <summary>
/// Live Galileo OSNMA Subframe Assembler & Cryptographic Verifier (clean-room implementation per
/// Galileo OSNMA SIS ICD v1.1 & RX Guidelines v1.3).
///
/// Pipeline (all steps validated against a live ZED-F9P E1-B capture):
///   1. Page timing: each E1-B page is placed in GST from the in-band time words (WT0/WT5/WT6 TOW = page start + 1 s)
///      and the local arrival time, never from the PC clock alone (a few seconds of PC clock error would put
///      pages in the wrong subframe slot).
///   2. Assembles 30-second OSNMA subframes (15 x 2s pages -> 120-bit HKROOT + 480-bit MACK) per satellite and keeps
///      the latest CRC-valid navigation words (WT1..6, WT10) per satellite.
///   3. Reassembles DSM-KROOT (DSM_ID 0..11) and verifies its ECDSA P-256 signature and P_DK padding against the
///      locally trusted Public Key.
///   4. Parses the full MACK (Tag0, MACSEQ, COP, Tag&amp;Info list, TESLA key) and verifies each disclosed TESLA key
///      against the KROOT (or the last verified key).
///   5. Verifies ADKD=0 (ephemeris/clock, self- and cross-authentication) and ADKD=4 (timing) tags of subframe S with
///      the key disclosed in subframe S+30, over the navigation data received before S.
///   6. Verifies ADKD=12 (slow MAC) tags of subframe S, over the same data as ADKD=0, with the key disclosed ten
///      subframes later (S+330). That key is still secret long after the data was broadcast, so a replay of the
///      signal delayed by up to about five minutes cannot forge these tags.
///   7. Uses subframes with missing pages (docs/OSNMA_PROFILE.md, "Incomplete subframes"): a TESLA key put together with
///      pages of several satellites counts only if it hashes to the verified chain, and a tag that does not match in
///      such a subframe is inconclusive, never an alarm.
///   8. Incorporates 2-second Bitwise cross-check verdicts from TRISAT-Assist while preserving strict provenance honesty.
///
/// Not implemented: MACSEQ/MAC Look-up Table checks, CMAC-AES (MF=1), DSM-PKR (public key
/// renewal through the Merkle tree). Without a verified KROOT, tags are only checked for HMAC consistency with the
/// broadcast keys and are never reported as authenticated.
/// </summary>
public sealed class OsnmaLiveVerifier
{
    private const int SubframeSeconds = 30;
    private const int MackBits = 480;
    private const int PagesPerSubframe = 15;
    private const int MackPageBits = 32;
    /// <summary>An incomplete subframe is used this long after its end, so its last pages can still arrive.</summary>
    private const int IncompleteSettleSeconds = 4;
    /// <summary>
    /// Page slots of the E1-B words in the 30 s subframe (Galileo OS SIS ICD, nominal I/NAV layout). WT0, WT5 and WT6
    /// carry their own time.
    /// </summary>
    private static readonly Dictionary<int, int[]> NominalSlots = new()
    {
        [1] = [10], [2] = [0], [3] = [11], [4] = [1], [7] = [3], [8] = [4], [9] = [3], [10] = [4], [16] = [7, 14],
        [17] = [5], [18] = [5], [19] = [6], [20] = [6],
    };
    private static readonly TimeSpan AuthenticationValidity = TimeSpan.FromMinutes(5);
    /// <summary>ADKD=12 tags of subframe S use the TESLA key disclosed in S + 330 s (ten subframes after ADKD=0).</summary>
    public const int SlowMacKeyDelaySeconds = 11 * SubframeSeconds;
    private static readonly TimeSpan SlowMacValidity = TimeSpan.FromMinutes(10);
    private const int NavWordHistorySeconds = 15 * 60;

    private readonly object _sync = new();
    private readonly GstClockService _gstClock;

    // Trusted cryptographic anchors
    private string? _merkleRootHex;
    private int? _publicKeyId;
    private string? _publicKeyCompressedHex;

    // Verified active TESLA chain parameters
    private bool _hasVerifiedKroot;
    private bool _isAssistedBootstrap;
    private string? _krootHex;
    private string? _alphaHex;
    private int _wnKroot;
    private int _tow0Kroot;
    private int _keySizeBits = 128;
    private int _tagSizeBits = 40;
    private int _macFunction;
    private int _macltId = 34;
    private string? _dsmKrootHex;
    /// <summary>Verified DSM-KROOT of the next chain, not in force yet (chain renewal).</summary>
    private byte[]? _nextDsmKroot;
    private long? _latestSubframeStart;
    private byte? _lastSettledHeader;
    private string? _latestTeslaKeyHex;
    private OsnmaNmaHeader? _latestNmaHeader;

    // Most recent verified TESLA key (cache so each new key is checked against the previous one, not the KROOT)
    private long? _lastVerifiedKeyStart;
    private string? _lastVerifiedKeyHex;
    /// <summary>Last key put together from several satellites that did not verify, not to hash it again with every page.</summary>
    private string? _lastUnusableKeyHex;
    private long? _latestPageStart;

    // Broadcast (not yet signature-verified) DSM-KROOT parameters, used only for the unauthenticated consistency check
    private int _bcastKeySizeBits = 128;
    private int _bcastTagSizeBits = 40;
    private int _bcastMacFunction;

    // Local arrival time -> GST page-start offset, anchored on in-band time words
    private double? _arrivalToGstOffsetSeconds;

    // Subframe assembly buffers keyed by (Svid, SubframeGstStart total seconds)
    private readonly Dictionary<(int Svid, long SubframeGstStart), SubframeBuffer> _subframes = new();

    // DSM-KROOT multi-block reassembly keyed by DSM_ID (0..11)
    private readonly Dictionary<int, DsmBytes> _dsmKroots = new();

    // Latest CRC-valid navigation words per (Svid, WordType), newest last
    private readonly Dictionary<(int Svid, int WordType), List<(long Start, byte[] Data)>> _navWords = new();

    // TESLA keys disclosed per subframe start (raw) and those verified against the KROOT chain
    private readonly Dictionary<long, HashSet<string>> _disclosedKeys = new();
    private readonly Dictionary<long, string> _verifiedKeys = new();

    // MACK tags waiting for the key of the next subframe, keyed by subframe start
    private readonly Dictionary<long, List<PendingSubframeTags>> _pendingTags = new();

    // Per-satellite live telemetry & verification counters (E01..E36)
    private readonly Dictionary<int, SatelliteTracker> _satellites = new();

    // Aggregate counters
    private int _assembledSubframes;
    private int _verifiedTeslaKeys;
    private int _rejectedTeslaKeys;
    private int _verifiedTags;
    private int _verifiedSlowMacTags;
    private int _failedTags;
    private int _inconclusiveTags;
    private int _consistentUnauthenticatedTags;
    private int _inconsistentUnauthenticatedTags;
    private int _bitwiseMatches;
    private int _bitwiseMismatches;

    // Verification events waiting to be collected by the host (session log); bounded so an absent reader cannot grow it.
    private const int MaxQueuedEvents = 10_000;
    private readonly List<OsnmaLiveEvent> _events = new();
    private string? _lastRejectedDsmKrootHex;

    // Ephemeris decoded from navigation words covered by an authenticated ADKD=0 tag, per SVID
    private readonly Dictionary<int, AuthenticatedEphemeris> _authenticatedEphemerides = new();

    public OsnmaLiveVerifier(GstClockService? gstClock = null)
    {
        _gstClock = gstClock ?? new GstClockService();
    }

    public GstClockService Clock => _gstClock;

    /// <summary>
    /// Returns and clears the verification events (DSM-KROOT, TESLA keys, tags) recorded since the last call.
    /// </summary>
    public IReadOnlyList<OsnmaLiveEvent> DrainEvents()
    {
        lock (_sync)
        {
            if (_events.Count == 0)
                return Array.Empty<OsnmaLiveEvent>();
            var drained = _events.ToArray();
            _events.Clear();
            return drained;
        }
    }

    private void RecordEventLocked(OsnmaLiveEventKind kind, string message, DateTimeOffset utc)
    {
        if (_events.Count < MaxQueuedEvents)
            _events.Add(new OsnmaLiveEvent(utc, kind, message));
    }

    private static string FormatGst(long totalSeconds)
    {
        var g = GstTime.FromTotalSeconds(totalSeconds);
        return $"WN {g.WeekNumber} TOW {g.TowSeconds}";
    }

    /// <summary>
    /// Loads official Merkle Tree / Public Key XML files to arm live ECDSA P-256 verification.
    /// </summary>
    public OsnmaAssistMaterial LoadEuspaXmlKeys(string? merkleTreeXmlPath, string? publicKeyXmlPath)
    {
        var material = EuspaOsnmaXmlLoader.LoadAssistMaterialFromXmlFiles(merkleTreeXmlPath, publicKeyXmlPath);
        ApplyAssistMaterial(material, isAssistedSource: false);
        lock (_sync)
        {
            // Over-the-air DSM-KROOT blocks may already be complete: try them now that a Public Key is available.
            TryActivateBufferedDsmKrootLocked(DateTimeOffset.UtcNow);
        }
        return material;
    }

    /// <summary>
    /// Applies bootstrap material, either from a local trusted source (XML, isAssistedSource=false)
    /// or from a remote TRISAT-Assist server (isAssistedSource=true).
    ///
    /// Trust model: a remote Assist server is NOT a trust anchor (it is reached over plain HTTP and is
    /// unauthenticated). From an assisted source this method therefore:
    ///   * never accepts trust anchors (Merkle Root / Public Key) that differ from the locally loaded ones,
    ///   * never accepts pre-computed KROOT parameters without a signature,
    ///   * only activates a KROOT from a raw DSM-KROOT whose ECDSA P-256 signature and P_DK padding verify
    ///     against the locally trusted Public Key.
    /// </summary>
    public bool ApplyAssistMaterial(OsnmaAssistMaterial material, bool isAssistedSource = true)
    {
        lock (_sync)
        {
            LastAssistRejectionReason = null;

            if (isAssistedSource)
                return ApplyRemoteAssistMaterialLocked(material);

            if (!string.IsNullOrWhiteSpace(material.MerkleRootHex))
                _merkleRootHex = material.MerkleRootHex.Trim().ToUpperInvariant();

            if (material.PublicKeyId.HasValue)
                _publicKeyId = material.PublicKeyId.Value;

            if (!string.IsNullOrWhiteSpace(material.PublicKeyCompressedHex))
                _publicKeyCompressedHex = material.PublicKeyCompressedHex.Trim().ToUpperInvariant();

            if (material.NmaHeaderByte.HasValue)
                _latestNmaHeader = OsnmaNmaHeader.Parse(material.NmaHeaderByte.Value);

            if (!string.IsNullOrWhiteSpace(material.DsmKrootHex))
            {
                var dsmBytes = Convert.FromHexString(material.DsmKrootHex.Trim());
                return TryVerifyAndActivateDsmKrootLocked(dsmBytes, isAssistedSource, DateTimeOffset.UtcNow);
            }

            // Direct pre-verified KROOT parameters (only accepted when explicitly supplied by trusted local config)
            if (!string.IsNullOrWhiteSpace(material.KrootHex) &&
                !string.IsNullOrWhiteSpace(material.AlphaHex) &&
                material.WnKroot.HasValue &&
                material.Tow0Kroot.HasValue)
            {
                _krootHex = material.KrootHex.Trim().ToUpperInvariant();
                _alphaHex = material.AlphaHex.Trim().ToUpperInvariant();
                _wnKroot = material.WnKroot.Value;
                _tow0Kroot = material.Tow0Kroot.Value;
                _keySizeBits = material.KeySizeBits > 0 ? material.KeySizeBits : 128;
                _tagSizeBits = material.TagSizeBits > 0 ? material.TagSizeBits : 40;
                _macltId = material.MacltId > 0 ? material.MacltId : 34;
                _macFunction = 0;
                _hasVerifiedKroot = true;
                _isAssistedBootstrap = isAssistedSource;
                OnKrootActivatedLocked(sameChain: false, DateTimeOffset.UtcNow);
                return true;
            }

            return !string.IsNullOrWhiteSpace(_publicKeyCompressedHex) || !string.IsNullOrWhiteSpace(_merkleRootHex);
        }
    }

    /// <summary>
    /// Why the last remote (assisted) bootstrap was rejected, or null if it was accepted.
    /// </summary>
    public string? LastAssistRejectionReason { get; private set; }

    private bool ApplyRemoteAssistMaterialLocked(OsnmaAssistMaterial material)
    {
        if (string.IsNullOrWhiteSpace(_publicKeyCompressedHex))
        {
            LastAssistRejectionReason =
                "No locally trusted Public Key loaded; remote Assisted OSNMA material cannot be authenticated.";
            return false;
        }

        if (!string.IsNullOrWhiteSpace(material.PublicKeyCompressedHex) &&
            !string.Equals(material.PublicKeyCompressedHex.Trim(), _publicKeyCompressedHex, StringComparison.OrdinalIgnoreCase))
        {
            LastAssistRejectionReason = "Remote Public Key does not match the locally trusted Public Key.";
            return false;
        }

        if (!string.IsNullOrWhiteSpace(material.MerkleRootHex) &&
            !string.IsNullOrWhiteSpace(_merkleRootHex) &&
            !string.Equals(material.MerkleRootHex.Trim(), _merkleRootHex, StringComparison.OrdinalIgnoreCase))
        {
            LastAssistRejectionReason = "Remote Merkle Root does not match the locally trusted Merkle Root.";
            return false;
        }

        if (string.IsNullOrWhiteSpace(material.DsmKrootHex))
        {
            LastAssistRejectionReason = "Remote material carries no signed DSM-KROOT; unsigned KROOT parameters are ignored.";
            return false;
        }

        byte[] dsmBytes;
        try
        {
            dsmBytes = Convert.FromHexString(material.DsmKrootHex.Trim());
        }
        catch (FormatException)
        {
            LastAssistRejectionReason = "Remote DSM-KROOT is not valid hex.";
            return false;
        }

        // The NMA header is part of the signed message, so a forged value only makes verification fail.
        if (material.NmaHeaderByte.HasValue && _latestNmaHeader is null)
            _latestNmaHeader = OsnmaNmaHeader.Parse(material.NmaHeaderByte.Value);

        if (!TryVerifyAndActivateDsmKrootLocked(dsmBytes, isAssistedSource: true, DateTimeOffset.UtcNow))
        {
            LastAssistRejectionReason = "Remote DSM-KROOT failed ECDSA P-256 / P_DK verification against the local Public Key.";
            return false;
        }

        return true;
    }

    /// <summary>
    /// Exports current trusted/assembled material so TRISAT-Assist Server can bootstrap remote clients immediately.
    /// </summary>
    public OsnmaAssistMaterial ExportAssistMaterial()
    {
        lock (_sync)
        {
            return new OsnmaAssistMaterial(
                MerkleRootHex: _merkleRootHex,
                PublicKeyId: _publicKeyId,
                PublicKeyType: _publicKeyCompressedHex is not null ? "ECDSA P-256/SHA-256" : null,
                PublicKeyCompressedHex: _publicKeyCompressedHex,
                DsmKrootHex: _dsmKrootHex,
                KrootHex: _hasVerifiedKroot ? _krootHex : null,
                AlphaHex: _hasVerifiedKroot ? _alphaHex : null,
                WnKroot: _hasVerifiedKroot ? _wnKroot : null,
                Tow0Kroot: _hasVerifiedKroot ? _tow0Kroot : null,
                KeySizeBits: _keySizeBits,
                TagSizeBits: _tagSizeBits,
                MacltId: _macltId,
                NmaHeaderByte: _latestNmaHeader?.RawByte,
                Source: "Assisted OSNMA");
        }
    }

    /// <summary>
    /// Ingests a decoded Galileo I/NAV E1-B nominal page.
    /// <paramref name="pageGst"/> is the GST at the start of the page when the caller knows it (tests, replay);
    /// otherwise the page is placed from in-band time words and its arrival time <paramref name="nowUtcOverride"/>
    /// (default: now). Returns the GST page start used, or null while no time word has been seen yet.
    /// </summary>
    public GstTime? IngestPage(ParsedGalileoINavPage page, GstTime? pageGst = null, DateTimeOffset? nowUtcOverride = null)
    {
        if (page.Svid < 1 || page.Svid > 36)
            return null;

        var receivedUtc = nowUtcOverride ?? DateTimeOffset.UtcNow;

        if (page.DecodedGst.HasValue)
            _gstClock.ReportReceiverGst(page.DecodedGst.Value, nowUtcOverride);

        lock (_sync)
        {
            long? start = pageGst.HasValue
                ? pageGst.Value.TotalSeconds
                : ResolvePageStartLocked(page, receivedUtc);
            if (start is null)
                return null;

            long pageStart = start.Value;
            var effectiveGst = GstTime.FromTotalSeconds(pageStart);

            var tracker = GetOrCreateTrackerLocked(page.Svid);
            tracker.LastSeenUtc = receivedUtc;
            tracker.LastGstSeconds = pageStart;

            if (!page.CrcValid)
                return effectiveGst;

            StoreNavWordLocked(page.Svid, page.WordType, page.Data128Bytes, pageStart);

            if (!page.HasNonZeroOsnma)
                return effectiveGst;

            tracker.HasOsnmaSignal = true;
            tracker.LastHkrootHex = page.HkrootHex;
            tracker.LastMackHex = page.MackHex;

            long sfStart = pageStart - Mod(pageStart, SubframeSeconds);
            int pageIdx = (int)(Mod(pageStart, SubframeSeconds) / 2);

            // A page delivered late could fill the slot of a lost one, and its OSNMA bits would then look like tampering
            bool placedByTimeWord = page.DecodedGst.HasValue || page.DecodedTowOnly.HasValue;
            if (!placedByTimeWord && !pageGst.HasValue && NominalSlots.TryGetValue(page.WordType, out var slots) && !slots.Contains(pageIdx))
                return effectiveGst;

            var key = (page.Svid, sfStart);
            if (!_subframes.TryGetValue(key, out var buf))
            {
                buf = new SubframeBuffer(page.Svid, sfStart);
                _subframes[key] = buf;
            }

            // The time rule of a whole subframe for one page: never looser, since the page ends before its subframe does
            buf.SetPage(pageIdx, page, placedByTimeWord, inTime: IsTimeAcceptable(pageStart + 2, receivedUtc));
            if (pageIdx == 0)
                _latestNmaHeader = OsnmaNmaHeader.Parse(page.HkrootByte);

            if (_latestSubframeStart is not { } latest || sfStart > latest)
            {
                _latestSubframeStart = sfStart;
                if (_nextDsmKroot is { } next && sfStart > DsmKrootGst(next))
                    ActivateDsmKrootLocked(next, isAssistedSource: false, receivedUtc);
            }

            // DSM-KROOT bytes are taken from settled subframes only: a late page can still correct its slot until then
            if (buf.IsComplete && !buf.DsmCollected)
            {
                buf.DsmCollected = true;
                CollectDsmKrootBytesLocked(buf, receivedUtc);
            }
            foreach (var older in _subframes.Where(kv => kv.Key.Svid == page.Svid && kv.Key.SubframeGstStart < sfStart && !kv.Value.DsmCollected)
                         .Select(kv => kv.Value).ToList())
            {
                older.DsmCollected = true;
                CollectDsmKrootBytesLocked(older, receivedUtc);
            }

            if (buf.IsComplete && !buf.Processed)
            {
                buf.Processed = true;
                _assembledSubframes++;
                ProcessCompletedSubframeLocked(buf, receivedUtc);
            }

            if (_latestPageStart is not { } latestPage || pageStart > latestPage)
            {
                _latestPageStart = pageStart;
                long settled = pageStart - SubframeSeconds - IncompleteSettleSeconds;
                foreach (var other in _subframes.Values.Where(b => b.SubframeStart <= settled && !b.IncompleteProcessed && !b.IsComplete).ToList())
                {
                    other.IncompleteProcessed = true;
                    ProcessIncompleteSubframeLocked(other, receivedUtc);
                }
            }
            if (!buf.Processed)
                TryAssembledKeyLocked(sfStart, pageIdx, receivedUtc);

            PruneLocked(sfStart);
            return effectiveGst;
        }
    }

    /// <summary>
    /// Records the outcome of a 2-second Bitwise cross-check against a trusted TRISAT-Assist reference station.
    /// </summary>
    public void RecordBitwiseResult(BitwiseCheckResult result)
    {
        if (!result.HasReference)
            return;

        lock (_sync)
        {
            var tracker = GetOrCreateTrackerLocked(result.Svid);
            tracker.HasOsnmaSignal = true;
            tracker.LastGstSeconds = result.GstSeconds;
            tracker.LastSeenUtc = DateTimeOffset.UtcNow;

            if (result.Matched)
            {
                _bitwiseMatches++;
                tracker.BitwiseMatches++;
            }
            else
            {
                _bitwiseMismatches++;
                tracker.BitwiseMismatches++;
            }
        }
    }

    /// <summary>
    /// Verifies a standalone TESLA key + HMAC-SHA-256 tag over a padded OSNMA message M against the active KROOT
    /// (guarded by GstClockService time-sync verification).
    /// </summary>
    public bool VerifyLiveTagWithTeslaKey(
        int svid,
        string teslaKeyHex,
        GstTime keyGst,
        byte[] paddedMessage,
        string expectedTagHex,
        DateTimeOffset? nowUtcOverride = null)
    {
        if (!_gstClock.IsSubframeTimeAcceptable(keyGst, GstClockService.OsnmaMaxTeslaSyncOffsetSeconds, nowUtcOverride))
        {
            lock (_sync)
            {
                _failedTags++;
                GetOrCreateTrackerLocked(svid).FailedTags++;
            }
            return false;
        }

        lock (_sync)
        {
            if (!_hasVerifiedKroot || _krootHex is null || _alphaHex is null)
                return false;

            bool keyOk = OsnmaEngine.VerifyTeslaKeyAgainstKroot(
                teslaKeyHex,
                keyGst.WeekNumber,
                keyGst.TowSeconds,
                _krootHex,
                _wnKroot,
                _tow0Kroot,
                _alphaHex,
                _keySizeBits);

            if (!keyOk)
            {
                _failedTags++;
                GetOrCreateTrackerLocked(svid).FailedTags++;
                return false;
            }

            _verifiedTeslaKeys++;
            _latestTeslaKeyHex = teslaKeyHex.ToUpperInvariant();

            string computedTag = OsnmaEngine.ComputeTruncatedTag(teslaKeyHex, paddedMessage, _tagSizeBits);
            bool tagOk = string.Equals(computedTag, expectedTagHex, StringComparison.OrdinalIgnoreCase);

            var tracker = GetOrCreateTrackerLocked(svid);
            tracker.HasOsnmaSignal = true;
            tracker.LastGstSeconds = keyGst.TotalSeconds;
            tracker.LastSeenUtc = nowUtcOverride ?? DateTimeOffset.UtcNow;

            if (tagOk)
            {
                _verifiedTags++;
                tracker.AuthenticatedTags++;
                tracker.LastAuthenticatedUtc = nowUtcOverride ?? DateTimeOffset.UtcNow;
            }
            else
            {
                _failedTags++;
                tracker.FailedTags++;
            }

            return tagOk;
        }
    }

    /// <summary>
    /// Returns a thread-safe snapshot of the live OSNMA verification session.
    /// A satellite counts as authenticated while it has an ADKD=0 tag verified in the last 5 minutes.
    /// </summary>
    public OsnmaLiveSummary GetSummary(bool hasAnyInavMessages, DateTimeOffset? nowUtcOverride = null)
    {
        var now = nowUtcOverride ?? DateTimeOffset.UtcNow;
        lock (_sync)
        {
            var statuses = _satellites.Values
                .OrderBy(t => t.Svid)
                .Select(t => new OsnmaSatelliteStatus(
                    t.Svid,
                    t.HasOsnmaSignal,
                    t.AuthenticatedTags,
                    t.FailedTags,
                    t.BitwiseMatches,
                    t.BitwiseMismatches,
                    t.LastHkrootHex,
                    t.LastMackHex,
                    t.LastGstSeconds,
                    t.LastSeenUtc))
                .ToList();

            var authSvids = _satellites.Values
                .Where(t => t.AuthenticatedTags > 0 && t.LastAuthenticatedUtc is { } at && now - at <= AuthenticationValidity)
                .Select(t => t.Svid)
                .OrderBy(s => s)
                .ToList();

            int activeOsnmaSats = statuses.Count(s => s.HasOsnmaSignal);

            OsnmaReceptionStatus status;
            string details;

            if (_failedTags > 0 || _bitwiseMismatches > 0)
            {
                status = OsnmaReceptionStatus.TamperDetected;
                details = $"OSNMA integrity alert: {_failedTags} crypto tag failure(s), {_bitwiseMismatches} bitwise mismatch(es) across {activeOsnmaSats} Galileo SV(s).";
            }
            else if (_verifiedTags > 0 && authSvids.Count > 0)
            {
                status = OsnmaReceptionStatus.Authenticated;
                var modeLabel = _isAssistedBootstrap ? "Assisted ECDSA+TESLA" : "Autonomous ECDSA+TESLA";
                var svList = string.Join(",", authSvids.Select(s => $"E{s:D2}"));
                details = $"Live OSNMA authenticated ({modeLabel}): {_verifiedTags} tag(s) & {_verifiedTeslaKeys} TESLA key(s) verified · authenticated SVs {svList}.";
            }
            else if (_bitwiseMatches > 0)
            {
                status = OsnmaReceptionStatus.BitwiseVerified;
                details = $"Bitwise reference cross-check active: {_bitwiseMatches} / {_bitwiseMatches + _bitwiseMismatches} 40-bit OSNMA frames matched Assisted OSNMA reference.";
            }
            else if (hasAnyInavMessages || activeOsnmaSats > 0)
            {
                status = OsnmaReceptionStatus.Unverified;
                var anchorInfo = _hasVerifiedKroot
                    ? $"KROOT verified · {_verifiedTeslaKeys} TESLA key(s) verified · awaiting tags with complete navigation data"
                    : (_publicKeyCompressedHex is not null
                        ? "Public Key loaded · assembling DSM-KROOT"
                        : "Load the public key files or connect Assisted OSNMA for live authentication");
                var consistency = _consistentUnauthenticatedTags + _inconsistentUnauthenticatedTags > 0
                    ? $" · {_consistentUnauthenticatedTags}/{_consistentUnauthenticatedTags + _inconsistentUnauthenticatedTags} tag(s) HMAC-consistent with broadcast TESLA keys (not authenticated)"
                    : string.Empty;
                details = $"Galileo I/NAV received ({activeOsnmaSats} SV(s) with OSNMA bits, {_assembledSubframes} subframe(s) assembled). {anchorInfo}{consistency}.";
            }
            else
            {
                status = OsnmaReceptionStatus.NotAvailable;
                details = "Awaiting Galileo I/NAV telemetry from USB serial, BLE, or UDP bridge.";
            }

            return new OsnmaLiveSummary(
                Status: status,
                NmaHeader: _latestNmaHeader,
                HasTrustedPublicKey: !string.IsNullOrWhiteSpace(_publicKeyCompressedHex),
                HasVerifiedKroot: _hasVerifiedKroot,
                IsAssistedBootstrap: _isAssistedBootstrap,
                ActiveKrootHex: _hasVerifiedKroot ? _krootHex : null,
                LatestTeslaKeyHex: _latestTeslaKeyHex,
                AssembledSubframes: _assembledSubframes,
                VerifiedTeslaKeys: _verifiedTeslaKeys,
                VerifiedTags: _verifiedTags,
                FailedTags: _failedTags,
                ActiveOsnmaSatellites: activeOsnmaSats,
                AuthenticatedSvids: authSvids,
                SatelliteStatuses: statuses,
                DetailText: details,
                InconclusiveTags: _inconclusiveTags,
                ConsistentUnauthenticatedTags: _consistentUnauthenticatedTags,
                InconsistentUnauthenticatedTags: _inconsistentUnauthenticatedTags,
                RejectedTeslaKeys: _rejectedTeslaKeys,
                VerifiedSlowMacTags: _verifiedSlowMacTags,
                SlowMacSvids: _satellites.Values
                    .Where(t => t.LastSlowMacUtc is { } at && now - at <= SlowMacValidity)
                    .Select(t => t.Svid).OrderBy(x => x).ToList(),
                EphemerisSvids: _authenticatedEphemerides
                    .Where(e => e.Value.Ephemeris.IsHealthy &&
                        Math.Abs(GalileoPvtSolver.WrapWeek(GstTime.FromUtc(now).TowSeconds - e.Value.Ephemeris.Toe))
                            <= GalileoPvtSolver.MaxEphemerisAgeSeconds)
                    .Select(e => e.Key).OrderBy(x => x).ToList());
        }
    }

    public void Reset()
    {
        lock (_sync)
        {
            _subframes.Clear();
            _dsmKroots.Clear();
            _satellites.Clear();
            _navWords.Clear();
            _disclosedKeys.Clear();
            _verifiedKeys.Clear();
            _pendingTags.Clear();
            _authenticatedEphemerides.Clear();
            _assembledSubframes = 0;
            _verifiedTeslaKeys = 0;
            _rejectedTeslaKeys = 0;
            _verifiedTags = 0;
            _verifiedSlowMacTags = 0;
            _failedTags = 0;
            _inconclusiveTags = 0;
            _consistentUnauthenticatedTags = 0;
            _inconsistentUnauthenticatedTags = 0;
            _bitwiseMatches = 0;
            _bitwiseMismatches = 0;
            _latestTeslaKeyHex = null;
            _lastVerifiedKeyStart = null;
            _lastVerifiedKeyHex = null;
            _lastUnusableKeyHex = null;
            _latestPageStart = null;
            _nextDsmKroot = null;
            _latestSubframeStart = null;
            _lastSettledHeader = null;
        }
    }

    // =========================================================================
    // Page timing & navigation data store
    // =========================================================================

    private long? ResolvePageStartLocked(ParsedGalileoINavPage page, DateTimeOffset receivedUtc)
    {
        double receivedSec = (receivedUtc - DateTimeOffset.UnixEpoch).TotalSeconds;
        long? fromWord = null;

        if (page.CrcValid)
        {
            if (page.DecodedGst is { } gst)
            {
                fromWord = TimeWordToPageStart(gst.TotalSeconds);
            }
            else if (page.DecodedTowOnly is { } towOnly && _arrivalToGstOffsetSeconds.HasValue)
            {
                // WT6 carries TOW only: take the week from the current estimate (nearest candidate).
                double estimate = receivedSec + _arrivalToGstOffsetSeconds.Value;
                long week = (long)Math.Floor(estimate / GstTime.SecondsPerWeek);
                long best = long.MaxValue;
                for (long w = week - 1; w <= week + 1; w++)
                {
                    long candidate = TimeWordToPageStart(w * GstTime.SecondsPerWeek + towOnly);
                    if (Math.Abs(candidate - estimate) < Math.Abs(best - estimate))
                        best = candidate;
                }
                fromWord = best;
            }
        }

        if (fromWord.HasValue)
        {
            _arrivalToGstOffsetSeconds = fromWord.Value - receivedSec;
            return fromWord.Value;
        }

        if (_arrivalToGstOffsetSeconds is null)
            return null;

        double g = receivedSec + _arrivalToGstOffsetSeconds.Value;
        return (long)Math.Round(g / 2.0, MidpointRounding.AwayFromZero) * 2;
    }

    /// <summary>
    /// The TOW broadcast in WT0/WT5/WT6 is the GST at the page start + 1 s (always odd on live signals).
    /// Even values (synthetic pages) are taken as the page start itself.
    /// </summary>
    private static long TimeWordToPageStart(long timeWordTotalSeconds)
        => Mod(timeWordTotalSeconds, 2) == 1 ? timeWordTotalSeconds - 1 : timeWordTotalSeconds;

    private void StoreNavWordLocked(int svid, int wordType, byte[] data128, long pageStart)
    {
        if (wordType is not (>= 1 and <= 6 or 10))
            return;

        var key = (svid, wordType);
        if (!_navWords.TryGetValue(key, out var list))
        {
            list = new List<(long, byte[])>();
            _navWords[key] = list;
        }

        if (list.Count > 0 && list[^1].Start == pageStart)
            list[^1] = (pageStart, data128);
        else
            list.Add((pageStart, data128));

        // ADKD=12 tags need the words of ten subframes ago
        while (list.Count > 40 || list[0].Start < pageStart - NavWordHistorySeconds)
            list.RemoveAt(0);
    }

    private (long Start, byte[] Data)? LatestNavWordBeforeLocked(int svid, int wordType, long cutoff)
    {
        if (!_navWords.TryGetValue((svid, wordType), out var list))
            return null;
        for (int i = list.Count - 1; i >= 0; i--)
        {
            if (list[i].Start < cutoff)
                return list[i];
        }
        return null;
    }

    /// <summary>
    /// Appends the ADKD navigation data of satellite <paramref name="prnD"/> authenticated by a tag in the subframe
    /// starting at <paramref name="sfStart"/>: the words received before that subframe start.
    /// ADKD=0: WT1[6..125] WT2[6..125] WT3[6..127] WT4[6..125] WT5[6..72] (549 bits).
    /// ADKD=4: WT6[6..104] WT10[86..127] (141 bits). ADKD=12 covers the same data as ADKD=0.
    /// <paramref name="fresh"/> is true when every word comes from the immediately preceding subframe(s), so a
    /// mismatch cannot be explained by a stale copy.
    /// </summary>
    private bool AppendNavDataLocked(BitWriter w, int prnD, int adkd, long sfStart, out bool fresh)
    {
        fresh = true;
        (int Wt, int From, int Len, int MaxAge)[] segments = adkd switch
        {
            0 or 12 => [(1, 6, 120, 30), (2, 6, 120, 30), (3, 6, 122, 30), (4, 6, 120, 30), (5, 6, 67, 30)],
            4 => [(6, 6, 99, 30), (10, 86, 42, 60)],
            _ => []
        };
        if (segments.Length == 0)
            return false;

        foreach (var (wt, from, len, maxAge) in segments)
        {
            var word = LatestNavWordBeforeLocked(prnD, wt, sfStart);
            if (word is null)
                return false;
            if (word.Value.Start < sfStart - maxAge)
                fresh = false;
            w.WriteBitsFrom(word.Value.Data, from, len);
        }
        return true;
    }

    // =========================================================================
    // Subframe processing: DSM-KROOT, TESLA keys, MACK tags
    // =========================================================================

    /// <summary>
    /// HKROOT is one byte per page: NMA header, DSM_ID | BID, then 13 bytes of the DSM block. Once a subframe is
    /// settled, any CRC-valid page in it whose subframe also has the DSM_ID | BID page gives its byte, so the DSM-KROOT
    /// does not need complete subframes. Slots that received two different pages are skipped. The ECDSA signature
    /// still decides.
    /// </summary>
    private void CollectDsmKrootBytesLocked(SubframeBuffer sf, DateTimeOffset receivedUtc)
    {
        // Phones lose pages, so complete subframes can be rare: the same "Don't use" header in two settled subframes in a
        // row (any satellites) is enough. One alone could be a late page placed in the wrong slot.
        if (!sf.Conflicted.Contains(0) && sf.Pages[0] is { } headerPage)
        {
            if (OsnmaNmaHeader.Parse(headerPage.HkrootByte).Nmas == OsnmaNmasStatus.DontUse && headerPage.HkrootByte == _lastSettledHeader)
                DiscardAuthenticationLocked(receivedUtc);
            _lastSettledHeader = headerPage.HkrootByte;
        }

        if (sf.Conflicted.Contains(1) || sf.Pages[1] is not { } idPage)
            return;
        int dsmId = idPage.HkrootByte >> 4;
        if (dsmId > 11)
            return; // DSM_ID 0..11 carry DSM-KROOT, 12..15 carry DSM-PKR (OSNMA SIS ICD v1.1 Section 3.2.2)

        int blockStart = (idPage.HkrootByte & 0x0F) * 13;
        if (!_dsmKroots.TryGetValue(dsmId, out var dsm))
            _dsmKroots[dsmId] = dsm = new DsmBytes();

        bool changed = false;
        for (int i = 2; i <= 14; i++)
        {
            if (!sf.Conflicted.Contains(i) && sf.Pages[i] is { } page && dsm.Put(blockStart + i - 2, page.HkrootByte))
                changed = true;
        }
        if (!changed)
            return;

        if (dsm.Has(3))
            ReadBroadcastKrootParameters(dsm.Data);
        TryActivateDsmKrootLocked(dsmId, receivedUtc);
    }

    private void ProcessCompletedSubframeLocked(SubframeBuffer sf, DateTimeOffset receivedUtc)
    {
        // 1. Assemble 120-bit (15-byte) HKROOT and 480-bit (60-byte) MACK
        var hkroot = new byte[15];
        var mack = new byte[60];
        for (int i = 0; i < 15; i++)
        {
            var p = sf.Pages[i]!;
            hkroot[i] = p.HkrootByte;
            Buffer.BlockCopy(p.MackBytes, 0, mack, i * 4, 4);
        }

        // Byte 0 of HKROOT = NMA Header; Byte 1 = DSM Header (DSM_ID 4b | DSM_BID 4b); Bytes 2..14 = 104-bit DSM block
        var nmaHeader = OsnmaNmaHeader.Parse(hkroot[0]);
        _latestNmaHeader = nmaHeader;

        // NMAS "don't use" / reserved: the MACK must not be used for authentication. "Don't use" is acted on before a
        // signature confirms it: after a key revocation the confirmation needs a key this receiver may not have, and
        // believing it can only take trust away.
        if (nmaHeader.Nmas == OsnmaNmasStatus.DontUse)
            DiscardAuthenticationLocked(receivedUtc);
        if (nmaHeader.Nmas is OsnmaNmasStatus.DontUse or OsnmaNmasStatus.Reserved)
            return;

        if (MackLayoutLocked() is not { } layout)
            return;
        var keyBytes = new byte[layout.Lk / 8];
        GalileoINavParser.CopyBits(mack, layout.Nt * (layout.Lt + 16), keyBytes, 0, layout.Lk);
        if (keyBytes.All(b => b == 0))
            return;
        string keyHex = Convert.ToHexString(keyBytes);
        var (tag0, cop0, tags) = ParseMack(mack, layout.Nt, layout.Lt, _ => true);

        long s = sf.SubframeStart;

        // 2. TESLA key disclosed in this subframe (authenticates the tags of subframe s - 30)
        if (!_disclosedKeys.TryGetValue(s, out var keySet))
        {
            keySet = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            _disclosedKeys[s] = keySet;
        }
        keySet.Add(keyHex);

        // Loose time synchronisation: the subframe must end close to the independent network GST, otherwise the
        // key may already have been public when the tags were received (OSNMA SIS ICD v1.1 Section 6.6).
        bool timeOk = IsTimeAcceptable(s + SubframeSeconds, receivedUtc);

        if (_hasVerifiedKroot && timeOk && !_verifiedKeys.ContainsKey(s))
            TryVerifyDisclosedKeyLocked(s, keyHex, receivedUtc);

        // 3. Queue this subframe's tags until the key of subframe s + 30 is known
        if (!_pendingTags.TryGetValue(s, out var pendingList))
        {
            pendingList = new List<PendingSubframeTags>();
            _pendingTags[s] = pendingList;
        }
        // A late page can complete a subframe already used as incomplete: its verified tags are not counted twice
        var earlier = pendingList.Find(p => p.PrnA == sf.Svid);
        if (earlier is not null)
            pendingList.Remove(earlier);
        pendingList.Add(new PendingSubframeTags(sf.Svid, s, (int)nmaHeader.Nmas, tag0, cop0, tags, timeOk, earlier?.AuthenticatedTags));
        ProcessPendingTagsAroundLocked(s, receivedUtc);
    }

    /// <summary>Tags that wait for the key disclosed in <paramref name="s"/> (ADKD 0/4 and ADKD 12), and those sent in it.</summary>
    private void ProcessPendingTagsAroundLocked(long s, DateTimeOffset receivedUtc)
    {
        ProcessPendingTagsLocked(s - SubframeSeconds, receivedUtc);
        ProcessPendingTagsLocked(s, receivedUtc);
        ProcessPendingTagsLocked(s - SlowMacKeyDelaySeconds, receivedUtc);
    }

    private void ReadBroadcastKrootParameters(byte[] block0)
    {
        _bcastMacFunction = block0[1] & 0x03;
        int ks = DecodeKeySizeBits((block0[2] >> 4) & 0x0F);
        int ts = DecodeTagSizeBits(block0[2] & 0x0F);
        if (ks > 0) _bcastKeySizeBits = ks;
        if (ts > 0) _bcastTagSizeBits = ts;
    }

    private void TryActivateBufferedDsmKrootLocked(DateTimeOffset now)
    {
        foreach (var dsmId in _dsmKroots.Keys.ToList())
            TryActivateDsmKrootLocked(dsmId, now);
    }

    private void TryActivateDsmKrootLocked(int dsmId, DateTimeOffset now)
    {
        if (string.IsNullOrWhiteSpace(_publicKeyCompressedHex))
            return;
        if (!_dsmKroots.TryGetValue(dsmId, out var received) || !received.Has(1))
            return;

        int expectedBlocks = DecodeNbDk((received.Data[0] >> 4) & 0x0F);
        if (expectedBlocks <= 0 || !received.Has(expectedBlocks * 13))
            return;

        var assembled = received.Data[..(expectedBlocks * 13)];

        if (_hasVerifiedKroot && string.Equals(Convert.ToHexString(assembled), _dsmKrootHex, StringComparison.OrdinalIgnoreCase))
            return;
        if (_nextDsmKroot is { } next && next.AsSpan().SequenceEqual(assembled))
            return;

        TryVerifyAndActivateDsmKrootLocked(assembled, isAssistedSource: false, now);
    }

    /// <summary>
    /// Loose time synchronisation: the independent network GST must be close to the end of what was received, otherwise
    /// the key may already have been public (OSNMA SIS ICD v1.1 Section 6.6).
    /// </summary>
    private bool IsTimeAcceptable(long endGst, DateTimeOffset receivedUtc) => _gstClock.IsSubframeTimeAcceptable(
        GstTime.FromTotalSeconds(endGst), GstClockService.OsnmaMaxTeslaSyncOffsetSeconds, receivedUtc);

    /// <summary>Number of tags, tag bits and key bits: from the verified KROOT, or from the broadcast one before that.</summary>
    private (int Nt, int Lt, int Lk)? MackLayoutLocked()
    {
        int lt = _hasVerifiedKroot ? _tagSizeBits : _bcastTagSizeBits;
        int lk = _hasVerifiedKroot ? _keySizeBits : _bcastKeySizeBits;
        if (lt <= 0 || lt > 64 || lk <= 0 || lk % 8 != 0)
            return null;
        int nt = (MackBits - lk) / (lt + 16);
        return nt < 1 || nt * (lt + 16) + lk > MackBits ? null : (nt, lt, lk);
    }

    /// <summary>
    /// MACK = Tag0 (lt) | MACSEQ (12) | COP (4) | (nt-1) x [Tag (lt) | PRN_D (8) | ADKD (4) | COP (4)] | Key (lk) | pad.
    /// <paramref name="has"/> says whether the pages of the tag with that index arrived.
    /// </summary>
    private static (ulong? Tag0, int Cop0, List<MackTag> Tags) ParseMack(byte[] mack, int nt, int lt, Func<int, bool> has)
    {
        var tags = new List<MackTag>();
        for (int i = 1; i < nt; i++)
        {
            if (!has(i))
                continue;
            int off = i * (lt + 16);
            int info = (int)GalileoINavParser.ReadBits(mack, off + lt, 16);
            tags.Add(new MackTag(i, GalileoINavParser.ReadBits(mack, off, lt), (info >> 8) & 0xFF, (info >> 4) & 0x0F, info & 0x0F));
        }
        return (has(0) ? GalileoINavParser.ReadBits(mack, 0, lt) : null, (int)GalileoINavParser.ReadBits(mack, lt + 12, 4), tags);
    }

    /// <summary>The different NMA statuses received in a subframe, from any satellite.</summary>
    private HashSet<OsnmaNmasStatus> StatusesInLocked(long sfStart) => _subframes.Values
        .Where(b => b.SubframeStart == sfStart).Select(b => b.CertainPage(0)).OfType<ParsedGalileoINavPage>()
        .Select(p => OsnmaNmaHeader.Parse(p.HkrootByte).Nmas).ToHashSet();

    private static bool AllowsMack(HashSet<OsnmaNmasStatus> statuses) =>
        statuses.Count > 0 && !statuses.Contains(OsnmaNmasStatus.DontUse) && !statuses.Contains(OsnmaNmasStatus.Reserved);

    /// <summary>
    /// Every satellite discloses the same key in a subframe, so its pieces can come from different ones (the most repeated
    /// value of each page). Used only if it hashes to the verified chain; otherwise nothing is reported, since a piece in
    /// the wrong slot gives a wrong key without any tampering.
    /// </summary>
    /// <param name="newPage">Page slot that has just arrived; nothing to do if it carries no part of the key.</param>
    private void TryAssembledKeyLocked(long sfStart, int? newPage, DateTimeOffset now)
    {
        if (!_hasVerifiedKroot || _verifiedKeys.ContainsKey(sfStart) || MackLayoutLocked() is not { } layout)
            return;
        int keyFrom = layout.Nt * (layout.Lt + 16);
        int firstPage = keyFrom / MackPageBits, lastPage = (keyFrom + layout.Lk - 1) / MackPageBits;
        if (newPage < firstPage || newPage > lastPage)
            return;
        // The OSNMA status must be known, from this subframe or the one before, and allow using the MACK
        var statuses = StatusesInLocked(sfStart);
        if (statuses.Count == 0)
            statuses = StatusesInLocked(sfStart - SubframeSeconds);
        if (!AllowsMack(statuses))
            return;

        var sources = _subframes.Values.Where(b => b.SubframeStart == sfStart).ToList();
        var w = new BitWriter();
        for (int i = firstPage; i <= lastPage; i++)
        {
            // Only the key bits are compared: the rest of the first and last page is different on each satellite
            int from = Math.Max(keyFrom - i * MackPageBits, 0);
            int length = Math.Min(keyFrom + layout.Lk - i * MackPageBits, MackPageBits) - from;
            var piece = sources.Select(b => b.TimelyMack(i)).OfType<byte[]>()
                .GroupBy(m => GalileoINavParser.ReadBits(m, from, length)).MaxBy(g => g.Count());
            if (piece is null)
                return;
            w.Write(piece.Key, length);
        }
        string keyHex = Convert.ToHexString(w.ToArray());
        if (keyHex == _lastUnusableKeyHex)
            return;
        if (TryVerifyDisclosedKeyLocked(sfStart, keyHex, now, assembled: true))
            ProcessPendingTagsAroundLocked(sfStart, now);
        else
            _lastUnusableKeyHex = keyHex;
    }

    /// <summary>Queues the tags of a subframe with missing pages: those whose own pages arrived in time.</summary>
    private void ProcessIncompleteSubframeLocked(SubframeBuffer sf, DateTimeOffset now)
    {
        var statuses = sf.CertainPage(0) is { } header ? [OsnmaNmaHeader.Parse(header.HkrootByte).Nmas] : StatusesInLocked(sf.SubframeStart);
        if (statuses.Count != 1 || !AllowsMack(statuses) || MackLayoutLocked() is not { } layout)
            return;

        var mack = new byte[MackBits / 8];
        var received = new bool[PagesPerSubframe];
        for (int i = 0; i < PagesPerSubframe; i++)
        {
            if (sf.TimelyMack(i) is not { } bytes)
                continue;
            received[i] = true;
            Buffer.BlockCopy(bytes, 0, mack, i * 4, 4);
        }
        bool Has(int tag)
        {
            int first = tag * (layout.Lt + 16);
            for (int i = first / MackPageBits; i <= (first + layout.Lt + 15) / MackPageBits; i++)
            {
                if (!received[i])
                    return false;
            }
            return true;
        }

        var (tag0, cop0, tags) = ParseMack(mack, layout.Nt, layout.Lt, Has);
        if (tag0 is null && tags.Count == 0)
            return;
        if (!_pendingTags.TryGetValue(sf.SubframeStart, out var pendingList))
            _pendingTags[sf.SubframeStart] = pendingList = new List<PendingSubframeTags>();
        pendingList.Add(new PendingSubframeTags(sf.Svid, sf.SubframeStart, (int)statuses.First(), tag0, cop0, tags, timeOk: true) { Incomplete = true });
        ProcessPendingTagsLocked(sf.SubframeStart, now);
    }

    /// <param name="assembled">Put together from several satellites, so a mismatch is not evidence against the signal.</param>
    private bool TryVerifyDisclosedKeyLocked(long keySubframeStart, string keyHex, DateTimeOffset now, bool assembled = false)
    {
        if (!_hasVerifiedKroot || _krootHex is null || _alphaHex is null)
            return false;

        bool ok;
        if (_lastVerifiedKeyStart is { } lastStart && _lastVerifiedKeyHex is not null && keySubframeStart >= lastStart
            && (keySubframeStart - lastStart) / SubframeSeconds <= 240)
        {
            // Hash down to the last verified key: K_{t-30} = trunc(SHA256(K_t || GST(t-30) || alpha))
            string cur = keyHex;
            for (long t = keySubframeStart; t > lastStart; t -= SubframeSeconds)
            {
                var g = GstTime.FromTotalSeconds(t - SubframeSeconds);
                cur = OsnmaEngine.ComputeTeslaKeyStep(cur, g.WeekNumber, g.TowSeconds, _alphaHex, _keySizeBits);
            }
            ok = string.Equals(cur, _lastVerifiedKeyHex, StringComparison.OrdinalIgnoreCase);
        }
        else
        {
            var g = GstTime.FromTotalSeconds(keySubframeStart);
            ok = OsnmaEngine.VerifyTeslaKeyAgainstKroot(
                keyHex, g.WeekNumber, g.TowSeconds, _krootHex, _wnKroot, _tow0Kroot, _alphaHex, _keySizeBits);
        }

        if (!ok && assembled)
            return false;
        if (!ok)
        {
            _rejectedTeslaKeys++;
            RecordEventLocked(OsnmaLiveEventKind.TeslaKeyRejected,
                $"TESLA key REJECTED (does not hash to the verified chain) · subframe {FormatGst(keySubframeStart)} · key {keyHex.ToUpperInvariant()}", now);
            return false;
        }

        _verifiedKeys[keySubframeStart] = keyHex.ToUpperInvariant();
        _verifiedTeslaKeys++;
        RecordEventLocked(OsnmaLiveEventKind.TeslaKeyVerified,
            $"TESLA key verified · subframe {FormatGst(keySubframeStart)} · key {keyHex.ToUpperInvariant()}", now);
        _latestTeslaKeyHex = keyHex.ToUpperInvariant();
        if (_lastVerifiedKeyStart is null || keySubframeStart > _lastVerifiedKeyStart)
        {
            _lastVerifiedKeyStart = keySubframeStart;
            _lastVerifiedKeyHex = keyHex.ToUpperInvariant();
        }
        return true;
    }

    private void OnKrootActivatedLocked(bool sameChain, DateTimeOffset now)
    {
        long krootGst = (long)_wnKroot * GstTime.SecondsPerWeek + _tow0Kroot - SubframeSeconds;
        if (!sameChain)
        {
            _verifiedKeys.Clear();
            // Keys disclosed before the new chain began belong to the old one
            foreach (var old in _disclosedKeys.Keys.Where(k => k <= krootGst).ToList())
                _disclosedKeys.Remove(old);
        }
        _lastVerifiedKeyStart = null;
        _lastVerifiedKeyHex = null;

        // Re-check keys and tags that arrived before the KROOT could be verified. Keys older than the KROOT cannot be
        // checked against it.
        foreach (var (s, keys) in _disclosedKeys.OrderBy(k => k.Key).ToList())
        {
            if (s < krootGst || _verifiedKeys.ContainsKey(s))
                continue;
            foreach (var key in keys)
            {
                if (TryVerifyDisclosedKeyLocked(s, key, now))
                    break;
            }
        }
        _lastUnusableKeyHex = null;
        foreach (var s in _subframes.Keys.Select(k => k.SubframeGstStart).Where(t => t >= krootGst).Distinct().OrderBy(t => t).ToList())
            TryAssembledKeyLocked(s, newPage: null, now);
        foreach (var s in _pendingTags.Keys.OrderBy(k => k).ToList())
            ProcessPendingTagsLocked(s, now);
    }

    /// <summary>
    /// Verifies the queued tags of subframe <paramref name="sfStart"/>: Tag0, ADKD=0 and ADKD=4 with the key disclosed
    /// in sfStart + 30, ADKD=12 with the key disclosed in sfStart + <see cref="SlowMacKeyDelaySeconds"/>.
    /// </summary>
    private void ProcessPendingTagsLocked(long sfStart, DateTimeOffset now)
    {
        if (!_pendingTags.TryGetValue(sfStart, out var entries))
            return;

        foreach (bool slow in new[] { false, true })
        {
            long keyStart = sfStart + (slow ? SlowMacKeyDelaySeconds : SubframeSeconds);
            _verifiedKeys.TryGetValue(keyStart, out var verifiedKey);
            string? broadcastKey = _disclosedKeys.TryGetValue(keyStart, out var ks) ? ks.FirstOrDefault() : null;
            if (verifiedKey is null && broadcastKey is null)
                continue;

            foreach (var entry in entries)
            {
                if (slow && !entry.Tags.Any(t => t.Adkd == 12))
                    continue;
                bool authDone = slow ? entry.SlowAuthenticationDone : entry.AuthenticationDone;
                bool consDone = slow ? entry.SlowConsistencyDone : entry.ConsistencyDone;
                if (verifiedKey is not null && entry.TimeOk && !authDone && _macFunction == 0)
                {
                    if (slow) entry.SlowAuthenticationDone = true; else entry.AuthenticationDone = true;
                    VerifyTagsLocked(entry, verifiedKey, _tagSizeBits, authenticated: true, slow, now);
                }
                else if (verifiedKey is null && broadcastKey is not null && !consDone && !entry.Incomplete && _bcastMacFunction == 0)
                {
                    if (slow) entry.SlowConsistencyDone = true; else entry.ConsistencyDone = true;
                    VerifyTagsLocked(entry, broadcastKey, _bcastTagSizeBits, authenticated: false, slow, now);
                }
            }
        }
    }

    private void VerifyTagsLocked(PendingSubframeTags entry, string keyHex, int lt, bool authenticated, bool slow, DateTimeOffset now)
    {
        var key = Convert.FromHexString(keyHex);

        if (slow)
        {
            foreach (var t in entry.Tags.Where(t => t.Adkd == 12))
                VerifyOneTagLocked(entry, key, lt, t.Tag, t.PrnD, t.Adkd, t.Cop, ctr: t.Index + 1, isTag0: false, authenticated, now);
            return;
        }

        // Tag0 authenticates the transmitting satellite's own ADKD=0 data (CTR = 1)
        if (entry.Tag0 is { } tag0)
            VerifyOneTagLocked(entry, key, lt, tag0, prnD: entry.PrnA, adkd: 0, cop: entry.Cop0, ctr: 1, isTag0: true, authenticated, now);

        foreach (var t in entry.Tags)
        {
            if (t.Adkd is not (0 or 4))
                continue; // Reserved ADKD values are ignored
            VerifyOneTagLocked(entry, key, lt, t.Tag, t.PrnD, t.Adkd, t.Cop, ctr: t.Index + 1, isTag0: false, authenticated, now);
        }
    }

    private void VerifyOneTagLocked(
        PendingSubframeTags entry, byte[] key, int lt, ulong expectedTag,
        int prnD, int adkd, int cop, int ctr, bool isTag0, bool authenticated, DateTimeOffset now)
    {
        if (prnD is < 1 or > 36 || (authenticated && entry.AuthenticatedTags.Contains(ctr)))
            return;

        // m = [PRN_D (8)] || PRN_A (8) || GST_SF (32) || CTR (8) || NMAS (2) || NavData || zero padding
        var w = new BitWriter();
        if (!isTag0)
            w.Write((ulong)prnD, 8);
        w.Write((ulong)entry.PrnA, 8);
        var gst = GstTime.FromTotalSeconds(entry.SubframeStart);
        w.Write(((ulong)(gst.WeekNumber & 0xFFF) << 20) | (uint)(gst.TowSeconds & 0xFFFFF), 32);
        w.Write((ulong)ctr, 8);
        w.Write((ulong)entry.Nmas, 2);
        // COP = 0 marks a dummy tag: the satellite's navigation data is not authenticated and the tag is computed over
        // zeros (OSNMA SIS ICD v1.1 Sections 4.2.1.2 and 6.7), as with the out-of-service E18.
        bool isDummy = cop == 0;
        bool fresh = true;
        if (isDummy)
        {
            for (int i = 0; i < (adkd == 4 ? 141 : 549); i++)
                w.Write(0UL, 1);
        }
        else if (!AppendNavDataLocked(w, prnD, adkd, entry.SubframeStart, out fresh))
        {
            return;
        }

        var mac = HMACSHA256.HashData(key, w.ToArray());
        bool match = GalileoINavParser.ReadBits(mac, 0, lt) == expectedTag;
        string tagLabel = $"E{prnD:D2} ADKD={adkd} {(isTag0 ? "Tag0" : $"Tag{ctr - 1}")} from E{entry.PrnA:D2} · subframe {FormatGst(entry.SubframeStart)}";

        if (!authenticated)
        {
            if (match) _consistentUnauthenticatedTags++;
            else _inconsistentUnauthenticatedTags++;
            RecordEventLocked(
                match ? OsnmaLiveEventKind.TagConsistentUnauthenticated : OsnmaLiveEventKind.TagInconsistentUnauthenticated,
                $"Tag {(match ? "HMAC-consistent" : "HMAC-INCONSISTENT")} with the broadcast key (NOT authenticated: no verified KROOT) · {tagLabel}",
                now);
            return;
        }

        if (isDummy && match)
        {
            RecordEventLocked(OsnmaLiveEventKind.TagDummy,
                $"Dummy tag, as intended (navigation data NOT authenticated) · {tagLabel}", now);
            return;
        }

        var tracker = GetOrCreateTrackerLocked(prnD);
        if (match)
        {
            _verifiedTags++;
            entry.AuthenticatedTags.Add(ctr);
            if (adkd == 12)
            {
                _verifiedSlowMacTags++;
                tracker.LastSlowMacUtc = now;
            }
            if (adkd == 0)
            {
                tracker.AuthenticatedTags++;
                tracker.LastAuthenticatedUtc = now;
            }
            RecordEventLocked(OsnmaLiveEventKind.TagAuthenticated, $"Tag AUTHENTICATED · {tagLabel}", now);
            if (adkd == 0)
                StoreAuthenticatedEphemerisLocked(prnD, entry.SubframeStart, now);
        }
        else if (fresh && !entry.Incomplete)
        {
            _failedTags++;
            tracker.FailedTags++;
            RecordEventLocked(OsnmaLiveEventKind.TagFailed, $"Tag FAILED (possible tampering) · {tagLabel}", now);
        }
        else
        {
            // Navigation data older than the tag's subframe can just be a data update; with missing pages, a page may be
            // in the wrong slot. Neither is evidence of tampering.
            _inconclusiveTags++;
            RecordEventLocked(OsnmaLiveEventKind.TagInconclusive,
                $"Tag inconclusive ({(fresh ? "subframe with missing pages" : "navigation data older than the tag's subframe")}) · {tagLabel}", now);
        }
    }

    /// <summary>
    /// Parses and cryptographically verifies a complete DSM-KROOT message (ECDSA P-256 signature DS + P_DK SHA-256 padding)
    /// per Galileo OSNMA SIS ICD v1.1 Section 6.3.2 & RX Guidelines Annex A.
    /// </summary>
    private bool TryVerifyAndActivateDsmKrootLocked(byte[] dsmBytes, bool isAssistedSource, DateTimeOffset now)
    {
        if (dsmBytes.Length < 104 || string.IsNullOrWhiteSpace(_publicKeyCompressedHex))
            return false;

        // Standard ECDSA P-256 / 128-bit KROOT layout (8 blocks = 104 bytes = 832 bits, as in Annex A):
        //   Byte 0:   NB_DK (4b) | PKID (4b)
        //   Byte 1:   CIDKR (2b) | reserved (2b) | HF (2b) | MF (2b)
        //   Byte 2:   KS (4b) | TS (4b)
        //   Byte 3:   MACLT (8b)
        //   Byte 4:   reserved (4b) | WN_k high (4b)
        //   Byte 5:   WN_k low (8b)
        //   Byte 6:   TOWH_k (8b)
        //   Bytes 7..12:  alpha (48b = 6 bytes)
        //   Bytes 13..:   KROOT (KS bits)
        //   => Signed message M = NMA_Header (1 byte) || DSM-KROOT[1 .. KROOT end]
        //   Then DS (ECDSA P-256 r||s = 64 bytes) and P_DK = trunc(SHA256(M || DS))
        int ksCode = (dsmBytes[2] >> 4) & 0x0F;
        int tsCode = dsmBytes[2] & 0x0F;
        int keyBits = DecodeKeySizeBits(ksCode);
        int tagBits = DecodeTagSizeBits(tsCode);
        if (keyBits <= 0 || tagBits <= 0)
            return false;
        int keyBytesLen = keyBits / 8;
        int dsOffset = 13 + keyBytesLen;
        int pdkOffset = dsOffset + 64;

        if (pdkOffset > dsmBytes.Length)
            return false;

        var dsHex = Convert.ToHexString(dsmBytes.AsSpan(dsOffset, 64));

        // Reconstruct signed message M = NMAHeader (1 byte) || dsmBytes[1 .. dsOffset-1]
        byte nmaHdr = _latestNmaHeader?.RawByte ?? 0x82; // Default Operational CID=0 CPKS=1 if NMA header not yet seen
        var signedM = new byte[dsOffset];
        signedM[0] = nmaHdr;
        Buffer.BlockCopy(dsmBytes, 1, signedM, 1, dsOffset - 1);

        bool sigOk = OsnmaEngine.VerifyEcdsaP256Sha256(_publicKeyCompressedHex, signedM, dsHex);
        if (!sigOk)
        {
            // Also test candidate NMA header values when DSM-KROOT is provided standalone without a preceding HKROOT byte
            byte[] fallbackHeaders = [0x82, 0x92, 0xA2, 0xB2, 0x42, 0x80, 0x84];
            foreach (byte candidate in fallbackHeaders)
            {
                if (candidate == nmaHdr) continue;
                signedM[0] = candidate;
                if (OsnmaEngine.VerifyEcdsaP256Sha256(_publicKeyCompressedHex, signedM, dsHex))
                {
                    sigOk = true;
                    _latestNmaHeader = OsnmaNmaHeader.Parse(candidate);
                    break;
                }
            }
        }

        if (!sigOk)
        {
            RecordKrootRejectionLocked(dsmBytes, "ECDSA P-256 signature does not verify with the local public key", now);
            return false;
        }

        // Verify P_DK padding if trailing padding bytes are present
        int pdkLen = dsmBytes.Length - pdkOffset;
        if (pdkLen > 0)
        {
            var mPlusDs = new byte[signedM.Length + 64];
            Buffer.BlockCopy(signedM, 0, mPlusDs, 0, signedM.Length);
            Buffer.BlockCopy(dsmBytes, dsOffset, mPlusDs, signedM.Length, 64);
            var expectedPdk = SHA256.HashData(mPlusDs);
            if (!expectedPdk.AsSpan(0, Math.Min(pdkLen, expectedPdk.Length))
                .SequenceEqual(dsmBytes.AsSpan(pdkOffset, Math.Min(pdkLen, expectedPdk.Length))))
            {
                RecordKrootRejectionLocked(dsmBytes, "P_DK padding mismatch", now);
                return false;
            }
        }

        long start = DsmKrootGst(dsmBytes);
        if (OsnmaNmaHeader.Parse(signedM[0]).Nmas == OsnmaNmasStatus.DontUse)
        {
            // The chain of this message is ready for when the status is operational again
            DiscardAuthenticationLocked(now);
        }
        else if (!IsSameChainLocked(dsmBytes))
        {
            if (_hasVerifiedKroot && start < (long)_wnKroot * GstTime.SecondsPerWeek + _tow0Kroot - SubframeSeconds)
            {
                RecordKrootRejectionLocked(dsmBytes, "it belongs to an earlier TESLA chain than the one in force", now);
                return false;
            }
            if (_latestSubframeStart is { } latest && latest <= start)
            {
                // End of chain (Receiver Guidelines v1.3, Table 2): the current chain stays in use until the new one applies
                _nextDsmKroot = dsmBytes;
                RecordEventLocked(OsnmaLiveEventKind.KrootVerified,
                    $"DSM-KROOT of the next TESLA chain verified · in force from {FormatGst(start + SubframeSeconds)}", now);
                return true;
            }
        }
        ActivateDsmKrootLocked(dsmBytes, isAssistedSource, now);
        return true;
    }

    /// <summary>GST of the KROOT: the key of the subframe before WN_K/TOWH_K.</summary>
    private static long DsmKrootGst(byte[] dsm) =>
        (((dsm[4] & 0x0FL) << 8) | dsm[5]) * GstTime.SecondsPerWeek + dsm[6] * 3600L - SubframeSeconds;

    private bool IsSameChainLocked(byte[] dsm) => _dsmKrootHex is { Length: > 26 } oldHex
        && (Convert.ToInt32(oldHex.Substring(2, 2), 16) >> 6) == (dsm[1] >> 6)
        && string.Equals(oldHex.Substring(14, 12), Convert.ToHexString(dsm, 7, 6), StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// NMA status "Don't use" (Receiver Guidelines v1.3, Table 3): the chain or key in use may be compromised, so the
    /// verified keys, the waiting tags and every authentication until now stop counting.
    /// </summary>
    private void DiscardAuthenticationLocked(DateTimeOffset now)
    {
        _verifiedKeys.Clear();
        _disclosedKeys.Clear();
        _pendingTags.Clear();
        _nextDsmKroot = null;
        if (_authenticatedEphemerides.Count == 0 && _satellites.Values.All(t => t.LastAuthenticatedUtc is null && t.LastSlowMacUtc is null))
            return;
        _authenticatedEphemerides.Clear();
        foreach (var t in _satellites.Values)
        {
            t.LastAuthenticatedUtc = null;
            t.LastSlowMacUtc = null;
        }
        RecordEventLocked(OsnmaLiveEventKind.OsnmaDontUse,
            "Galileo broadcasts the OSNMA status \"Don't use\": earlier authentications are discarded", now);
    }

    /// <summary>Puts a DSM-KROOT whose signature and padding were verified in force.</summary>
    private void ActivateDsmKrootLocked(byte[] dsmBytes, bool isAssistedSource, DateTimeOffset now)
    {
        int keyBits = DecodeKeySizeBits((dsmBytes[2] >> 4) & 0x0F);
        int tagBits = DecodeTagSizeBits(dsmBytes[2] & 0x0F);
        int wnK = ((dsmBytes[4] & 0x0F) << 8) | dsmBytes[5];
        int towhK = dsmBytes[6];
        var krootHex = Convert.ToHexString(dsmBytes.AsSpan(13, keyBits / 8));
        // The hourly DSM-KROOT of the same chain (CIDKR, alpha) keeps the keys already verified
        bool sameChain = IsSameChainLocked(dsmBytes);
        if (_nextDsmKroot is { } next && next.AsSpan().SequenceEqual(dsmBytes))
            _nextDsmKroot = null;
        _dsmKrootHex = Convert.ToHexString(dsmBytes);
        _krootHex = krootHex;
        _alphaHex = Convert.ToHexString(dsmBytes.AsSpan(7, 6));
        _wnKroot = wnK;
        _tow0Kroot = towhK * 3600;
        _keySizeBits = keyBits;
        _tagSizeBits = tagBits;
        _macltId = dsmBytes[3];
        _macFunction = dsmBytes[1] & 0x03;
        _hasVerifiedKroot = true;
        _isAssistedBootstrap = isAssistedSource;
        RecordEventLocked(OsnmaLiveEventKind.KrootVerified,
            $"DSM-KROOT verified (ECDSA P-256 with local public key PKID {_publicKeyId?.ToString() ?? "--"}) · source {(isAssistedSource ? "Assisted OSNMA" : "broadcast")} · KROOT {krootHex} · WN_K {wnK} TOWH_K {towhK} · key {keyBits} b · tag {tagBits} b",
            now);
        OnKrootActivatedLocked(sameChain, now);
    }

    /// <summary>
    /// Keeps the ephemeris decoded from exactly the words an authenticated ADKD=0 tag covered (the latest words received
    /// before the tag's subframe, as in <see cref="AppendNavDataLocked"/>).
    /// </summary>
    private void StoreAuthenticatedEphemerisLocked(int prnD, long sfStart, DateTimeOffset now)
    {
        byte[]? Word(int wt) => LatestNavWordBeforeLocked(prnD, wt, sfStart)?.Data;
        var eph = GalileoEphemerisDecoder.TryDecode(prnD, Word(1), Word(2), Word(3), Word(4), Word(5));
        if (eph is null)
            return;

        if (_authenticatedEphemerides.TryGetValue(prnD, out var existing) && existing.AuthenticatedSubframeGst > sfStart)
            return;

        bool isNewSet = existing is null || existing.Ephemeris.IodNav != eph.IodNav;
        _authenticatedEphemerides[prnD] = new AuthenticatedEphemeris(eph, sfStart, now);
        if (isNewSet)
        {
            RecordEventLocked(OsnmaLiveEventKind.EphemerisAuthenticated,
                $"Ephemeris AUTHENTICATED · E{prnD:D2} IODnav {eph.IodNav} toe {eph.Toe:F0} s · healthy {eph.IsHealthy} · subframe {FormatGst(sfStart)}",
                now);
        }
    }

    /// <summary>Latest OSNMA-authenticated ephemeris per Galileo SVID.</summary>
    public IReadOnlyDictionary<int, AuthenticatedEphemeris> GetAuthenticatedEphemerides()
    {
        lock (_sync)
            return new Dictionary<int, AuthenticatedEphemeris>(_authenticatedEphemerides);
    }

    /// <summary>Records a DSM-KROOT rejection once per distinct DSM-KROOT message (it is re-assembled every few subframes).</summary>
    private void RecordKrootRejectionLocked(byte[] dsmBytes, string reason, DateTimeOffset now)
    {
        var hex = Convert.ToHexString(dsmBytes);
        if (string.Equals(hex, _lastRejectedDsmKrootHex, StringComparison.OrdinalIgnoreCase))
            return;
        _lastRejectedDsmKrootHex = hex;
        RecordEventLocked(OsnmaLiveEventKind.KrootRejected, $"DSM-KROOT REJECTED: {reason}", now);
    }

    private SatelliteTracker GetOrCreateTrackerLocked(int svid)
    {
        if (!_satellites.TryGetValue(svid, out var tracker))
        {
            tracker = new SatelliteTracker(svid);
            _satellites[svid] = tracker;
        }
        return tracker;
    }

    private void PruneLocked(long currentSfStart)
    {
        foreach (var k in _subframes.Keys.Where(k => k.SubframeGstStart < currentSfStart - 300).ToList())
            _subframes.Remove(k);
        // ADKD=12 tags wait eleven subframes for their key
        long threshold = currentSfStart - SlowMacKeyDelaySeconds - 2 * SubframeSeconds;
        foreach (var k in _pendingTags.Keys.Where(k => k < threshold).ToList())
            _pendingTags.Remove(k);
        foreach (var k in _disclosedKeys.Keys.Where(k => k < threshold).ToList())
            _disclosedKeys.Remove(k);
        foreach (var k in _verifiedKeys.Keys.Where(k => k < threshold).ToList())
            _verifiedKeys.Remove(k);
    }

    private static long Mod(long value, long m) => ((value % m) + m) % m;

    private static int DecodeNbDk(int code) => code switch
    {
        1 => 7,
        2 => 8,
        3 => 9,
        4 => 10,
        5 => 11,
        6 => 12,
        7 => 13,
        8 => 14,
        _ => 0
    };

    // OSNMA SIS ICD v1.1 Table 10 (KS) and Table 11 (TS)
    private static int DecodeKeySizeBits(int code) => code switch
    {
        0 => 96,
        1 => 104,
        2 => 112,
        3 => 120,
        4 => 128,
        5 => 160,
        6 => 192,
        7 => 224,
        8 => 256,
        _ => 0
    };

    private static int DecodeTagSizeBits(int code) => code switch
    {
        5 => 20,
        6 => 24,
        7 => 28,
        8 => 32,
        9 => 40,
        _ => 0
    };

    private sealed record MackTag(int Index, ulong Tag, int PrnD, int Adkd, int Cop);

    /// <summary>The bytes of one DSM-KROOT received so far (up to 16 blocks of 13 bytes), from any satellite and subframe.</summary>
    private sealed class DsmBytes
    {
        private readonly bool[] _have = new bool[16 * 13];
        public byte[] Data { get; } = new byte[16 * 13];

        /// <summary>
        /// Stores one byte; a different value replaces only that byte. A page delivered late (USB bursts) can be
        /// placed in the wrong page slot, so dropping every byte on a mismatch would lose minutes of reception; the
        /// wrong byte is corrected when the page is broadcast again, and a new DSM-KROOT replaces its bytes the same
        /// way. Only a DSM-KROOT whose ECDSA signature verifies is ever used.
        /// </summary>
        public bool Put(int index, byte value)
        {
            if (_have[index] && Data[index] == value)
                return false;
            Data[index] = value;
            _have[index] = true;
            return true;
        }

        /// <summary>True when the first <paramref name="count"/> bytes have been received.</summary>
        public bool Has(int count) => _have.AsSpan(0, count).IndexOf(false) < 0;
    }

    private sealed class PendingSubframeTags(int prnA, long subframeStart, int nmas, ulong? tag0, int cop0, List<MackTag> tags, bool timeOk,
        HashSet<int>? authenticatedTags = null)
    {
        public int PrnA { get; } = prnA;
        public long SubframeStart { get; } = subframeStart;
        public int Nmas { get; } = nmas;
        /// <summary>Null when its pages did not arrive.</summary>
        public ulong? Tag0 { get; } = tag0;
        public int Cop0 { get; } = cop0;
        public List<MackTag> Tags { get; } = tags;
        public bool TimeOk { get; } = timeOk;
        /// <summary>Some of its pages are missing: a mismatch is not evidence of tampering.</summary>
        public bool Incomplete { get; init; }
        /// <summary>CTR of the tags already verified.</summary>
        public HashSet<int> AuthenticatedTags { get; } = authenticatedTags ?? new();
        public bool AuthenticationDone { get; set; }
        public bool ConsistencyDone { get; set; }
        public bool SlowAuthenticationDone { get; set; }
        public bool SlowConsistencyDone { get; set; }
    }

    private sealed class BitWriter
    {
        private readonly List<byte> _bytes = new();
        private int _bitCount;

        public void Write(ulong value, int bits)
        {
            for (int i = bits - 1; i >= 0; i--)
                WriteBit((int)((value >> i) & 1UL));
        }

        public void WriteBitsFrom(byte[] src, int fromBit, int len)
        {
            for (int i = 0; i < len; i++)
                WriteBit(GalileoINavParser.GetBit(src, fromBit + i));
        }

        private void WriteBit(int bit)
        {
            if ((_bitCount & 7) == 0)
                _bytes.Add(0);
            if (bit != 0)
                _bytes[^1] |= (byte)(0x80 >> (_bitCount & 7));
            _bitCount++;
        }

        public byte[] ToArray() => _bytes.ToArray(); // zero-padded to a byte boundary
    }

    private sealed class SubframeBuffer
    {
        public int Svid { get; }
        public long SubframeStart { get; }
        public ParsedGalileoINavPage?[] Pages { get; } = new ParsedGalileoINavPage?[15];
        public bool Processed { get; set; }
        /// <summary>Its tags were taken although pages are missing.</summary>
        public bool IncompleteProcessed { get; set; }
        private readonly bool[] _inTime = new bool[15];
        /// <summary>Its DSM-KROOT bytes were taken (when it completed, or once the satellite moved on to a later subframe).</summary>
        public bool DsmCollected { get; set; }
        /// <summary>
        /// Page slots that received two different pages, the later one without a time word: one of them was delivered
        /// late and placed by its arrival time, so the slot's content is uncertain.
        /// </summary>
        public HashSet<int> Conflicted { get; } = new();
        private int _receivedCount;

        public SubframeBuffer(int svid, long subframeStart)
        {
            Svid = svid;
            SubframeStart = subframeStart;
        }

        public bool IsComplete => _receivedCount == 15;

        /// <summary>The page of a slot whose content is certain, or null.</summary>
        public ParsedGalileoINavPage? CertainPage(int index) => Conflicted.Contains(index) ? null : Pages[index];

        /// <summary>The 32 MACK bits of a slot that is certain and arrived in time, or null.</summary>
        public byte[]? TimelyMack(int index) => _inTime[index] ? CertainPage(index)?.MackBytes : null;

        /// <param name="placedByTimeWord">The page's own GST gave its position, so it is certainly in the right slot.</param>
        public void SetPage(int index, ParsedGalileoINavPage page, bool placedByTimeWord, bool inTime)
        {
            if (Pages[index] is { } old)
            {
                if (placedByTimeWord)
                    Conflicted.Remove(index);
                else if (!old.Osnma40Hex.Equals(page.Osnma40Hex, StringComparison.OrdinalIgnoreCase) || old.CrcValid != page.CrcValid)
                    Conflicted.Add(index);
            }
            else
            {
                _receivedCount++;
            }
            Pages[index] = page;
            _inTime[index] = inTime;
        }
    }

    private sealed class SatelliteTracker
    {
        public int Svid { get; }
        public bool HasOsnmaSignal { get; set; }
        public int AuthenticatedTags { get; set; }
        public int FailedTags { get; set; }
        public int BitwiseMatches { get; set; }
        public int BitwiseMismatches { get; set; }
        public string? LastHkrootHex { get; set; }
        public string? LastMackHex { get; set; }
        public long? LastGstSeconds { get; set; }
        public DateTimeOffset LastSeenUtc { get; set; } = DateTimeOffset.UtcNow;
        public DateTimeOffset? LastAuthenticatedUtc { get; set; }
        public DateTimeOffset? LastSlowMacUtc { get; set; }

        public SatelliteTracker(int svid) => Svid = svid;
    }
}
