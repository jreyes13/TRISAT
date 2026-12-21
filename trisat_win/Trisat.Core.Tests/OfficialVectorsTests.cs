using System;
using System.Collections.Concurrent;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using Trisat.Core.Engines;
using Trisat.Core.Models;
using Trisat.Core.Parsers;
using Trisat.Core.Services;
using Xunit;
using Xunit.Abstractions;

namespace Trisat.Core.Tests;

/// <summary>
/// The official OSNMA test vectors (Receiver Guidelines v1.3, Annex B; audit F19). They belong to EUSPA/GSC and are not
/// in the repository: without docs/EUSPA/test_vectors the test only says so. Their keys are test keys, loaded here only.
/// The same cases and limits as trisat_web/tests/test_official_vectors.py.
/// </summary>
public class OfficialVectorsTests(ITestOutputHelper output)
{
    /// <param name="SilentFrom">Seconds from the start in which the status is "Don't use" (or OSNMA is off).</param>
    private sealed record Case(string Folder, int Tree, int Pkid, int Keys, int Tags, int SilentFrom = -1, int SilentTo = -1, int? NextPkid = null);

    private static readonly Case[] Cases =
    [
        new("configuration_1", 1, 1, 119, 12_000),
        new("configuration_2", 2, 2, 119, 11_000),
        new("eoc_step1", 2, 7, 119, 13_000), // the next chain's KROOT arrives while this one is in force
        new("eoc_step2", 2, 7, 119, 13_000), // the chain changes at 1800 s
        new("crev_step1", 2, 7, 59, 6_000, 1830, 3600),
        new("crev_step2", 2, 7, 60, 6_000, 0, 1800),
        new("crev_step3", 2, 7, 119, 13_000),
        new("npk_step1", 2, 7, 119, 12_000),
        new("npk_step2", 2, 7, 119, 13_000),
        new("npk_step2", 2, 8, 73, 8_000), // the new key signs from 1800 s only
        new("npk_step2", 2, 7, 119, 13_000, NextPkid: 8), // the user loads the new key file at 1800 s (audit F20)
        new("npk_step3", 2, 8, 119, 13_000),
        new("pkrev_step1", 2, 8, 59, 6_000, 1830, 3600),
        new("nmt_step2", 3, 1, 73, 8_000),
        new("nmt_step3", 3, 1, 119, 12_000),
        new("oam_step1", 3, 1, 59, 6_000, 1830, 3600),
        new("oam_step2", 3, 1, 0, 0, 0, 3600),
    ];

    private static string? Root()
    {
        for (var d = new DirectoryInfo(AppContext.BaseDirectory); d is not null; d = d.Parent)
        {
            var path = Path.Combine(d.FullName, "docs", "EUSPA", "test_vectors");
            if (Directory.Exists(path))
                return path;
        }
        return null;
    }

    [Fact]
    public void OfficialVectors_VerifyWithoutFailures()
    {
        if (Root() is not { } root)
        {
            output.WriteLine("NOT RUN: official vectors not in docs/EUSPA/test_vectors");
            return;
        }
        var problems = new ConcurrentBag<string>();
        Parallel.ForEach(Cases, c => output.WriteLine(Run(root, c, problems)));
        Assert.True(problems.IsEmpty, string.Join(Environment.NewLine, problems.OrderBy(p => p)));
    }

    /// <summary>
    /// PKID 9 signs the other three vectors (pkrev_step2, pkrev_step3, nmt_step1) with ECDSA P-521, which TRISAT does not
    /// implement: the key is refused when it is loaded, so nothing can be authenticated with it.
    /// </summary>
    [Fact]
    public void P521Key_IsRefused()
    {
        if (Root() is not { } root)
        {
            output.WriteLine("NOT RUN: official vectors not in docs/EUSPA/test_vectors");
            return;
        }
        var verifier = new OsnmaLiveVerifier(new GstClockService());
        Assert.ThrowsAny<Exception>(() => verifier.LoadEuspaXmlKeys(Xml(root, 2, 9, "MerkleTree"), Xml(root, 2, 9, "PublicKey")));
        Assert.False(verifier.GetSummary(false).HasTrustedPublicKey);
    }

    private static string Xml(string root, int tree, int pkid, string kind) =>
        Directory.GetFiles(Path.Combine(root, "cryptographic_material", $"Merkle_tree_{tree}", kind), $"*PKID_{pkid}.xml").Single();

    private static string Run(string root, Case c, ConcurrentBag<string> problems)
    {
        string name = $"{c.Folder} tree {c.Tree} PKID {c.Pkid}";
        void Check(bool ok, string what) { if (!ok) problems.Add($"{name}: {what}"); }

        var clock = new GstClockService();
        clock.ApplyExternalNetworkUtc(DateTimeOffset.UtcNow, "test");
        var verifier = new OsnmaLiveVerifier(clock);
        verifier.LoadEuspaXmlKeys(Xml(root, c.Tree, c.Pkid, "MerkleTree"), Xml(root, c.Tree, c.Pkid, "PublicKey"));

        // The file name gives the GST of the first page; reception is one second into each page, on a clock set to GST
        string file = Directory.GetFiles(Path.Combine(root, "osnma_test_vectors", c.Folder), "*.csv").Single();
        var gst = DateTime.ParseExact(Path.GetFileNameWithoutExtension(file), "dd_MMM_yyyy_'GST'_HH_mm_ss", CultureInfo.InvariantCulture);
        var start = new DateTimeOffset(gst, TimeSpan.Zero).AddSeconds(-GstTime.DefaultLeapSeconds + 1);
        var satellites = File.ReadLines(file).Skip(1).Where(l => l.Length > 0).Select(l => l.Split(','))
            .Select(f => (Svid: int.Parse(f[0]), Bits: Convert.FromHexString(f[2].Trim()))).ToList();
        var last = start;
        for (int i = 0; i < satellites[0].Bits.Length / 30; i++)
        {
            last = start.AddSeconds(2 * i);
            if (i == 900 && c.NextPkid is { } next)
                verifier.LoadEuspaXmlKeys(Xml(root, c.Tree, next, "MerkleTree"), Xml(root, c.Tree, next, "PublicKey"));
            foreach (var (svid, bits) in satellites)
            {
                if (GalileoINavParser.TryParseFull240BitPage(svid, bits.AsSpan(30 * i, 30)) is not { } page)
                    continue;
                Check(page.CrcValid, "CRC");
                verifier.IngestPage(page, nowUtcOverride: last);
            }
            int s = 2 * i + 2;
            if (s % 30 != 0)
                continue;
            int count = verifier.GetSummary(true, nowUtcOverride: last).AuthenticatedSvids.Count;
            if (s >= c.SilentFrom && s <= c.SilentTo)
                Check(count == 0 && verifier.GetAuthenticatedEphemerides().Count == 0, $"{count} satellites authenticated at {s} s");
            else if (c.Folder.StartsWith("eoc") && s >= 300)
                Check(count >= 20, $"{count} satellites at {s} s: the chain renewal must not interrupt authentication");
        }
        var sum = verifier.GetSummary(true, nowUtcOverride: last);
        if (c.NextPkid is { } id)
            Check(verifier.DrainEvents().Any(e => e.Kind == OsnmaLiveEventKind.KrootVerified && e.Message.Contains($"PKID {id})")), "no KROOT with the new key");
        Check(sum.FailedTags == 0, $"{sum.FailedTags} failed tags");
        Check(sum.RejectedTeslaKeys == 0, $"{sum.RejectedTeslaKeys} rejected keys");
        Check(sum.VerifiedTeslaKeys == c.Keys, $"{sum.VerifiedTeslaKeys} keys, expected {c.Keys}");
        Check(c.Tags == 0 ? sum.VerifiedTags == 0 : sum.VerifiedTags >= c.Tags, $"{sum.VerifiedTags} tags");
        return $"{name}: {sum.VerifiedTeslaKeys} keys, {sum.VerifiedTags} tags ({sum.VerifiedSlowMacTags} slow MAC), {sum.FailedTags} failed";
    }
}
