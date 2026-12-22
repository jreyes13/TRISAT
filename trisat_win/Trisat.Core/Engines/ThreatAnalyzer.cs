using System.Globalization;
using Trisat.Core.Models;
using Trisat.Core.Services;

namespace Trisat.Core.Engines;

/// <summary>
/// Names the result of each check that the received data allows: signal levels, OSNMA and the Galileo time against the
/// clock of this computer. Simulated attacks are labelled as simulated and never hide a real alert.
/// </summary>
public sealed class ThreatAnalyzer
{
    private readonly OsnmaEngine _osnmaEngine = new();

    public ThreatAssessment Evaluate(
        IReadOnlyList<SatelliteInfo> satellites,
        IReadOnlyList<GalileoINavMessage> inavMessages,
        string gstRmsError,
        string dgpsStationId,
        string dgpsAge,
        ThreatSimulationFlags simulation,
        SkySource sky = SkySource.Received)
        => Evaluate(satellites, inavMessages, gstRmsError, dgpsStationId, dgpsAge, simulation, null, null, null, sky);

    public ThreatAssessment Evaluate(
        IReadOnlyList<SatelliteInfo> satellites,
        IReadOnlyList<GalileoINavMessage> inavMessages,
        string gstRmsError,
        string dgpsStationId,
        string dgpsAge,
        ThreatSimulationFlags simulation,
        OsnmaLiveSummary? liveOsnma,
        GstClockStatus? gstClock,
        BitwiseSessionStats? bitwiseStats,
        SkySource sky = SkySource.Received)
    {
        bool realOsnmaTamper = liveOsnma?.Status == OsnmaReceptionStatus.TamperDetected
                               || bitwiseStats?.HasMismatch == true;

        // Card 1: OSNMA Live Provenance & Verification
        var osnmaStatus = liveOsnma?.Status ?? _osnmaEngine.GetReceptionStatus(inavMessages);
        if (bitwiseStats?.HasMismatch == true)
            osnmaStatus = OsnmaReceptionStatus.TamperDetected;

        ThreatTone osnmaTone = ThreatTone.NotChecked;
        string osnmaStatusText;
        string osnmaDetails;
        if (osnmaStatus == OsnmaReceptionStatus.TamperDetected)
        {
            osnmaTone = ThreatTone.Alert;
            osnmaStatusText = bitwiseStats?.HasMismatch == true
                ? "BITWISE MISMATCH ALERT"
                : "OSNMA TAMPER DETECTED";
            osnmaDetails = bitwiseStats?.LastResult is { Matched: false, HasReference: true } mismatch
                ? mismatch.Reason
                : (liveOsnma?.DetailText ?? "Cryptographic OSNMA tag or TESLA key verification failed.");
        }
        else if (simulation.MacTamper)
        {
            osnmaTone = ThreatTone.Simulated;
            osnmaStatusText = "SIMULATED MAC TAMPER";
            osnmaDetails = "Simulated drill: a failed OSNMA tag is shown. The data received is not changed.";
        }
        else if (osnmaStatus == OsnmaReceptionStatus.Authenticated && liveOsnma is not null)
        {
            osnmaTone = ThreatTone.Clear;
            osnmaStatusText = liveOsnma.IsAssistedBootstrap
                ? "AUTHENTICATED (ASSISTED)"
                : "AUTHENTICATED (LIVE)";
            var nmaTag = liveOsnma.NmaHeader is not null ? $" | NMA: {liveOsnma.NmaHeader.Summary}" : string.Empty;
            osnmaDetails = liveOsnma.DetailText + nmaTag;
        }
        else if (osnmaStatus == OsnmaReceptionStatus.BitwiseVerified && liveOsnma is not null)
        {
            osnmaStatusText = "BITWISE VERIFIED (2s)";
            osnmaDetails = liveOsnma.DetailText;
        }
        else if (osnmaStatus == OsnmaReceptionStatus.NotAvailable)
        {
            osnmaStatusText = "NO I/NAV DATA";
            osnmaDetails = "Awaiting Galileo I/NAV telemetry from USB serial, BLE, or UDP bridge.";
        }
        else
        {
            osnmaStatusText = "I/NAV RECEIVED · UNVERIFIED";
            osnmaDetails = liveOsnma is not null
                ? liveOsnma.DetailText
                : $"{inavMessages.Count} navigation frames captured. Load the public key files or connect Assisted OSNMA for live verification.";
        }

        var (jammingTone, jammingStatus, jammingDetails) = Jamming(satellites, simulation, sky);
        var (spoofingTone, spoofingStatus, spoofingDetails) = Spoofing(
            realOsnmaTamper, osnmaTone == ThreatTone.Clear, simulation, sky, gstClock, bitwiseStats, gstRmsError);

        // Differential corrections: what the receiver reports. It is not a check, so it does not count in the header.
        bool isDgps = !string.IsNullOrWhiteSpace(dgpsStationId) && dgpsStationId != "N/A";

        return new ThreatAssessment(
            OsnmaStatus: osnmaStatus,
            OsnmaTone: osnmaTone,
            OsnmaStatusText: osnmaStatusText,
            OsnmaDetails: osnmaDetails,
            JammingTone: jammingTone,
            JammingStatusText: jammingStatus,
            JammingDetails: jammingDetails,
            SpoofingTone: spoofingTone,
            SpoofingStatusText: spoofingStatus,
            SpoofingDetails: spoofingDetails,
            IsDgpsActive: isDgps,
            DgpsStatusText: isDgps ? "CORRECTIONS IN USE" : "NO CORRECTIONS",
            DgpsDetails: $"As reported by the receiver. Station: {dgpsStationId} | Correction age: {dgpsAge}. The station is not checked.");
    }

    /// <summary>Mean C/N0 (dB-Hz) of the satellites with signal below which the signals are called weak.</summary>
    public const int WeakSignalCno = 25;

    private static (ThreatTone, string, string) Jamming(
        IReadOnlyList<SatelliteInfo> satellites, ThreatSimulationFlags simulation, SkySource sky)
    {
        var levels = satellites.Where(s => s.Cno > 0).Select(s => (double)s.Cno).ToList();
        int mean = levels.Count == 0 ? 0 : (int)Math.Round(levels.Average());
        if (simulation.Jamming)
            return (ThreatTone.Simulated, "SIMULATED JAMMING", $"Simulation: the signal levels on screen are lowered by 22 dB, to a mean of {mean} dB-Hz.");
        if (sky == SkySource.Simulated)
            return (ThreatTone.Simulated, "SIMULATED", SimulatedData);
        if (sky == SkySource.Predicted)
            return (ThreatTone.NotChecked, "NOT CHECKED", "The sky shown is predicted from the orbits: these signal levels are estimates.");
        if (levels.Count == 0)
            return (ThreatTone.NotChecked, "NOT CHECKED", "No satellite signals received.");
        string measured = $"Mean C/N0 of {mean} dB-Hz over {levels.Count} satellites with signal, as reported by the receiver.";
        return mean < WeakSignalCno
            ? (ThreatTone.Caution, "WEAK SIGNALS", $"{measured} Jamming does this, but so does being indoors or a covered antenna.")
            : (ThreatTone.Clear, "NORMAL LEVELS", measured);
    }

    private static (ThreatTone, string, string) Spoofing(
        bool osnmaFailed, bool osnmaAuthenticated, ThreatSimulationFlags simulation, SkySource sky,
        GstClockStatus? clock, BitwiseSessionStats? bitwise, string gstRmsError)
    {
        string error = gstRmsError is "N/A" or "" ? string.Empty : $" Range error reported by the receiver (GST): {gstRmsError}.";
        if (osnmaFailed)
            return (ThreatTone.Alert, "OSNMA CHECK FAILED", $"The navigation data received did not pass the OSNMA check: do not trust the position.{error}");
        if (clock is { IsTimeSpoofingSuspected: true, DriftSeconds: double drift })
        {
            string difference = string.Create(
                CultureInfo.InvariantCulture,
                $"Galileo time from the receiver differs by {drift:+0.0;-0.0;0.0} s from the reference ({clock.ClockSource}); the limit is {GstClockService.StrictSpoofingDriftThresholdSeconds:F0} s.");
            return clock.IsNetworkSynced
                ? (ThreatTone.Alert, "TIME MISMATCH", $"{difference} The signals may be old or false.")
                : (ThreatTone.Caution, "CLOCK MISMATCH", $"{difference} Either the clock of this computer is wrong or the signals are old or false: sync the clock to find out.");
        }
        if (simulation.Spoofing)
            return (ThreatTone.Simulated, "SIMULATED SPOOFING", "Simulated drill: a spoofing alert is shown. The data received is not changed.");
        if (simulation.Meaconing)
            return (ThreatTone.Simulated, "SIMULATED MEACONING", "Simulated drill: a replay alert is shown. The data received is not changed.");
        if (sky == SkySource.Simulated)
            return (ThreatTone.Simulated, "SIMULATED", SimulatedData);

        string time = clock?.DriftSeconds is double seconds
            ? string.Create(CultureInfo.InvariantCulture, $" Galileo time agrees with the reference ({clock.ClockSource}) within {Math.Abs(seconds):F1} s; shorter delays than {GstClockService.StrictSpoofingDriftThresholdSeconds:F0} s would not be noticed.")
            : " No Galileo time received to compare with the clock.";
        string matches = bitwise is { TotalChecked: > 0 }
            ? $" OSNMA fields equal to the reference server: {bitwise.MatchedCount} of {bitwise.TotalChecked}."
            : string.Empty;
        string rest = $"{time}{matches}{error} Signal levels, Doppler and satellite directions are not compared with the orbits.";
        return osnmaAuthenticated
            ? (ThreatTone.Clear, "NO SIGN FOUND", $"OSNMA verifies Galileo navigation data now. This protects those data, not the ranges or the other constellations.{rest}")
            : (ThreatTone.NotChecked, "NOT CHECKED", $"No satellite is authenticated with OSNMA now, so false signals could go unnoticed.{rest}");
    }

    private const string SimulatedData = "The data comes from the simulated stream: no signal is being received.";
}
