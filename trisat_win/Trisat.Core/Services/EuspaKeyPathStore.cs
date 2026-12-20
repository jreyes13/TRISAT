using System;
using System.IO;
using System.Text.Json;

namespace Trisat.Core.Services;

/// <summary>
/// Remembers the local EUSPA OSNMA XML files (MerkleTree / PublicKey) the user last loaded
/// successfully, so the trust anchors can be reloaded from the same local files at startup.
/// Only file paths are stored; the key material itself is always re-read and re-verified
/// from the XML files.
/// </summary>
public sealed class EuspaKeyPathStore
{
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };
    private readonly string _filePath;

    public EuspaKeyPathStore(string? filePath = null)
    {
        _filePath = filePath ?? GetDefaultPath();
    }

    public string FilePath => _filePath;

    public static string GetDefaultPath()
    {
        var baseDir = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
        if (string.IsNullOrWhiteSpace(baseDir))
            baseDir = Path.GetTempPath();
        return Path.Combine(baseDir, "TRISAT", "euspa_keys.json");
    }

    /// <summary>Returns the saved paths, or null when nothing was saved or the file is unreadable.</summary>
    public EuspaKeyPaths? Load()
    {
        try
        {
            if (!File.Exists(_filePath)) return null;
            var paths = JsonSerializer.Deserialize<EuspaKeyPaths>(File.ReadAllText(_filePath));
            if (paths is null) return null;
            return string.IsNullOrWhiteSpace(paths.MerkleTreeXmlPath) && string.IsNullOrWhiteSpace(paths.PublicKeyXmlPath)
                ? null
                : paths;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            return null;
        }
    }

    public void Save(EuspaKeyPaths paths)
    {
        var dir = Path.GetDirectoryName(_filePath);
        if (!string.IsNullOrEmpty(dir))
            Directory.CreateDirectory(dir);
        File.WriteAllText(_filePath, JsonSerializer.Serialize(paths, JsonOptions));
    }
}

public sealed record EuspaKeyPaths(string? MerkleTreeXmlPath, string? PublicKeyXmlPath)
{
    /// <summary>True when every non-empty path points to an existing file and at least one is set.</summary>
    public bool AllFilesExist =>
        (!string.IsNullOrWhiteSpace(MerkleTreeXmlPath) || !string.IsNullOrWhiteSpace(PublicKeyXmlPath))
        && (string.IsNullOrWhiteSpace(MerkleTreeXmlPath) || File.Exists(MerkleTreeXmlPath))
        && (string.IsNullOrWhiteSpace(PublicKeyXmlPath) || File.Exists(PublicKeyXmlPath));
}
