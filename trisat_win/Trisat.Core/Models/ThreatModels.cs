namespace Trisat.Core.Models;

/// <summary>
/// Reception and verification status for live Galileo I/NAV OSNMA telemetry.
/// Preserves strict data provenance: received pages are never marked verified without cryptographic or bitwise validation.
/// </summary>
public enum OsnmaReceptionStatus
{
    NotAvailable,
    Unverified,
    BitwiseVerified,
    Authenticated,
    TamperDetected
}

/// <summary>
/// Result of the standalone official Annex A cryptographic self-test vector (separate from live session status).
/// </summary>
public sealed record OsnmaSelfTestResult(
    bool Passed,
    bool DsmPkrPaddingPassed,
    bool EcdsaP256KrootPassed,
    bool DsmKrootPaddingPassed,
    bool TeslaChainPassed,
    bool MacSeqPassed,
    bool Adkd4Tag2Passed,
    string Summary,
    DateTimeOffset ExecutedAtUtc);

/// <summary>
/// Interactive threat simulation switches (for diagnostic/training drills, clearly flagged as simulated).
/// </summary>
public sealed record ThreatSimulationFlags(
    bool Jamming = false,
    bool Spoofing = false,
    bool Meaconing = false,
    bool MacTamper = false)
{
    public bool AnyActive => Jamming || Spoofing || Meaconing || MacTamper;
}

/// <summary>How serious a check result is. Without data it is <see cref="NotChecked"/>, never a good result.</summary>
public enum ThreatTone { Clear, NotChecked, Caution, Alert, Simulated }

/// <summary>Where the satellites on screen come from.</summary>
public enum SkySource { Received, Predicted, Simulated }

/// <summary>
/// Results of the checks shown in the Threats tab. There is no overall score: the header shows the most serious result.
/// Nothing here says that the position is authenticated.
/// </summary>
public sealed record ThreatAssessment(
    OsnmaReceptionStatus OsnmaStatus,
    ThreatTone OsnmaTone,
    string OsnmaStatusText,
    string OsnmaDetails,
    ThreatTone JammingTone,
    string JammingStatusText,
    string JammingDetails,
    ThreatTone SpoofingTone,
    string SpoofingStatusText,
    string SpoofingDetails,
    bool IsDgpsActive,
    string DgpsStatusText,
    string DgpsDetails)
{
    public ThreatTone OverallTone => Overall.Tone;
    public string OverallText => Overall.Text;

    /// <summary>A real alert is never hidden by a simulation.</summary>
    private (ThreatTone Tone, string Text) Overall
    {
        get
        {
            (ThreatTone Tone, string Text)[] all = [(SpoofingTone, SpoofingStatusText), (OsnmaTone, OsnmaStatusText), (JammingTone, JammingStatusText)];
            foreach (var tone in new[] { ThreatTone.Alert, ThreatTone.Simulated, ThreatTone.Caution })
                foreach (var item in all)
                    if (item.Tone == tone) return item;
            if (all.All(item => item.Tone == ThreatTone.Clear)) return (ThreatTone.Clear, "NO ALERTS");
            return (ThreatTone.NotChecked, all.Any(item => item.Tone == ThreatTone.Clear) ? "NO ALERTS, NOT ALL CHECKED" : "NOT CHECKED");
        }
    }
}
