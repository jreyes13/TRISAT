using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace Trisat.Core.Services;

/// <summary>
/// High-performance async UDP telemetry listener (default port 9090, also compatible with TRISAT-SDR :5005)
/// supporting NMEA 0183, TRISAT JSON, and RAW: binary UBX/SXblue datagrams.
/// <para>
/// While listening on the ESP32 bridge's port on its access point, it registers with the bridge by sending
/// <c>TRISAT_PING</c> every few seconds, as the Apple app does. The bridge sends unicast to registered clients and
/// broadcasts only while none is registered, so a passive listener lost its data as soon as an iPhone or iPad
/// registered (audit F23). Pings from other clients are not telemetry and are dropped here.
/// </para>
/// </summary>
public sealed class UdpTelemetryService : IDisposable
{
    private UdpClient? _client;
    private CancellationTokenSource? _cts;
    private long _packetsReceived;
    private long _bytesReceived;
    private long _registrationPingsSent;
    private long _pingsIgnored;

    public const string DiscoveryPing = "TRISAT_PING";

    /// <summary>The ESP32 bridge's access point address and port (firmware: 192.168.4.1, UDP 9090).</summary>
    public static readonly IPEndPoint DefaultEsp32Endpoint = new(IPAddress.Parse("192.168.4.1"), 9090);

    /// <summary>Where registration pings go; null turns them off. Only sent while listening on this port.</summary>
    public IPEndPoint? RegistrationTarget { get; set; } = DefaultEsp32Endpoint;

    /// <summary>Well under the firmware's 15 s client timeout, so one lost ping does not drop the registration.</summary>
    public TimeSpan RegistrationInterval { get; set; } = TimeSpan.FromSeconds(5);

    /// <summary>Pings go out only while this host has an address on the bridge's access point network.</summary>
    public Func<bool> IsOnBridgeNetwork { get; set; } = HasEsp32AccessPointAddress;

    public long RegistrationPingsSent => Interlocked.Read(ref _registrationPingsSent);
    public long PingsIgnored => Interlocked.Read(ref _pingsIgnored);

    public bool IsListening { get; private set; }
    public int Port { get; private set; } = 9090;
    public long PacketsReceived => Interlocked.Read(ref _packetsReceived);
    public long BytesReceived => Interlocked.Read(ref _bytesReceived);

    public event Action<string, IPEndPoint>? LineReceived;
    public event Action<byte[], IPEndPoint>? RawBinaryReceived;
    public event Action<string>? StatusChanged;

    public void Start(int port = 9090)
    {
        Stop();
        Port = port;

        try
        {
            var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            socket.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            socket.Bind(new IPEndPoint(IPAddress.Any, port));

            _client = new UdpClient { Client = socket };
            _cts = new CancellationTokenSource();
            IsListening = true;
            StatusChanged?.Invoke($"Listening on UDP :{port}");

            _ = Task.Run(() => ReceiveLoopAsync(_client, _cts.Token));
            if (RegistrationTarget is { } target && target.Port == port)
                _ = Task.Run(() => RegistrationLoopAsync(_client, target, _cts.Token));
        }
        catch (Exception ex)
        {
            IsListening = false;
            StatusChanged?.Invoke($"UDP Error (:{port}): {ex.Message}");
        }
    }

    public void Stop()
    {
        try
        {
            _cts?.Cancel();
            _client?.Close();
            _client?.Dispose();
        }
        catch
        {
            // Ignore shutdown errors
        }
        finally
        {
            _client = null;
            _cts?.Dispose();
            _cts = null;
            if (IsListening)
            {
                IsListening = false;
                StatusChanged?.Invoke("Disconnected");
            }
        }
    }

    private async Task ReceiveLoopAsync(UdpClient client, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested)
        {
            try
            {
                var result = await client.ReceiveAsync(ct).ConfigureAwait(false);
                var data = result.Buffer;
                if (data.Length == 0) continue;

                Interlocked.Increment(ref _packetsReceived);
                Interlocked.Add(ref _bytesReceived, data.Length);

                // Check for binary RAW: prefix (emitted by f9p_bridge.py and sxblue_reader.py)
                if (data.Length > 4 &&
                    data[0] == (byte)'R' && data[1] == (byte)'A' &&
                    data[2] == (byte)'W' && data[3] == (byte)':')
                {
                    var binaryPayload = new byte[data.Length - 4];
                    Buffer.BlockCopy(data, 4, binaryPayload, 0, binaryPayload.Length);
                    RawBinaryReceived?.Invoke(binaryPayload, result.RemoteEndPoint);
                    continue;
                }

                var text = Encoding.UTF8.GetString(data);
                if (text.Trim() == DiscoveryPing)
                {
                    Interlocked.Increment(ref _pingsIgnored); // another client registering with the bridge
                    continue;
                }
                var lines = text.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
                foreach (var rawLine in lines)
                {
                    var trimmed = rawLine.Trim();
                    if (trimmed.Length > 0)
                        LineReceived?.Invoke(trimmed, result.RemoteEndPoint);
                }
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            catch (SocketException ex)
            {
                if (!ct.IsCancellationRequested)
                    StatusChanged?.Invoke($"UDP Socket Warning: {ex.Message}");
            }
        }
    }

    private async Task RegistrationLoopAsync(UdpClient client, IPEndPoint target, CancellationToken ct)
    {
        var ping = Encoding.ASCII.GetBytes(DiscoveryPing + "\r\n");
        using var timer = new PeriodicTimer(RegistrationInterval);
        do
        {
            try
            {
                if (IsOnBridgeNetwork())
                {
                    await client.SendAsync(ping, target, ct).ConfigureAwait(false);
                    Interlocked.Increment(ref _registrationPingsSent);
                }
            }
            catch (OperationCanceledException) { return; }
            catch (ObjectDisposedException) { return; }
            catch (SocketException) { /* not reachable now; try again next tick */ }
        }
        while (await WaitTickAsync(timer, ct).ConfigureAwait(false));
    }

    private static async Task<bool> WaitTickAsync(PeriodicTimer timer, CancellationToken ct)
    {
        try { return await timer.WaitForNextTickAsync(ct).ConfigureAwait(false); }
        catch (OperationCanceledException) { return false; }
    }

    /// <summary>True when a local IPv4 address is in the bridge's 192.168.4.0/24 network (other than the bridge itself).</summary>
    public static bool HasEsp32AccessPointAddress()
    {
        try
        {
            foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (nic.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var addr in nic.GetIPProperties().UnicastAddresses)
                {
                    var b = addr.Address.GetAddressBytes();
                    if (addr.Address.AddressFamily == AddressFamily.InterNetwork && b[0] == 192 && b[1] == 168 && b[2] == 4 && b[3] != 1)
                        return true;
                }
            }
        }
        catch (NetworkInformationException) { }
        catch (PlatformNotSupportedException) { }
        return false;
    }

    public void Dispose() => Stop();
}
