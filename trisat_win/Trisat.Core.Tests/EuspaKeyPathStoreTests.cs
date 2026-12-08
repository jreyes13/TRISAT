using System.IO;
using Trisat.Core.Services;
using Xunit;

namespace Trisat.Core.Tests;

public sealed class EuspaKeyPathStoreTests
{
    private static string TempFile() =>
        Path.Combine(Path.GetTempPath(), "trisat-tests", Path.GetRandomFileName(), "euspa_keys.json");

    [Fact]
    public void Load_WithoutSavedFile_ReturnsNull()
    {
        Assert.Null(new EuspaKeyPathStore(TempFile()).Load());
    }

    [Fact]
    public void SaveThenLoad_RoundTripsPaths_AndChecksFilesExist()
    {
        var file = TempFile();
        var fixtures = Path.Combine(AppContext.BaseDirectory, "Fixtures");
        var merkle = Path.Combine(fixtures, "OSNMA_MerkleTree_20251210100000_newPKID_2.xml");
        var pk = Path.Combine(fixtures, "OSNMA_PublicKey_20251210100000_newPKID_2.xml");

        new EuspaKeyPathStore(file).Save(new EuspaKeyPaths(merkle, pk));
        var loaded = new EuspaKeyPathStore(file).Load();

        Assert.NotNull(loaded);
        Assert.Equal(merkle, loaded!.MerkleTreeXmlPath);
        Assert.Equal(pk, loaded.PublicKeyXmlPath);
        Assert.True(loaded.AllFilesExist);
        Assert.False(new EuspaKeyPaths(merkle, pk + ".missing").AllFilesExist);
        Assert.False(new EuspaKeyPaths(null, null).AllFilesExist);
    }

    [Fact]
    public void Load_CorruptFile_ReturnsNull()
    {
        var file = TempFile();
        Directory.CreateDirectory(Path.GetDirectoryName(file)!);
        File.WriteAllText(file, "{ not json");
        Assert.Null(new EuspaKeyPathStore(file).Load());
    }
}
