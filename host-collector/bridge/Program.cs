using System.Net;
using System.Text.Json;

namespace PCControlCenter;

internal static class Program
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private static ProcessReading[] processes = [];
    private static byte[]? snapshot;

    private static async Task Main(string[] args)
    {
        if (args is ["--foreground"])
        {
            await Foreground.ReportAsync();
            return;
        }

        using var listener = new HttpListener();
        listener.Prefixes.Add("http://127.0.0.1:9185/");
        listener.Start();
        var foreground = new Foreground();
        var pipe = Task.Run(foreground.ReceiveAsync);
        var tables = Task.Run(() => ReadProcesses(foreground));
        var sensors = Task.Run(() => ReadSensors(foreground));
        var http = Serve(listener);
        // Exit if a worker fails; the Java collector restarts the bridge.
        await await Task.WhenAny(pipe, tables, sensors, http);
    }

    private static async Task ReadSensors(Foreground foreground)
    {
        using var hardware = new Sensors();
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(1));
        do
        {
            var data = hardware.Read();
            data.Add("foregroundPid", foreground.Pid);
            data.Add("processes", Volatile.Read(ref processes));
            Volatile.Write(ref snapshot, JsonSerializer.SerializeToUtf8Bytes(data, Json));
        } while (await timer.WaitForNextTickAsync());
    }

    private static async Task ReadProcesses(Foreground foreground)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(1));
        var processTable = new ProcessTable();
        do
        {
            Volatile.Write(ref processes, processTable.Read(foreground.Pid));
        } while (await timer.WaitForNextTickAsync());
    }

    private static async Task Serve(HttpListener listener)
    {
        while (true)
        {
            var context = await listener.GetContextAsync();
            using var response = context.Response;
            response.KeepAlive = false;
            if (context.Request.HttpMethod != "GET" || context.Request.Url?.AbsolutePath != "/sensors")
            {
                response.StatusCode = 404;
                continue;
            }
            var data = Volatile.Read(ref snapshot);
            if (data is null)
            {
                response.StatusCode = 503;
                continue;
            }
            response.ContentType = "application/json";
            response.ContentLength64 = data.Length;
            try
            {
                await response.OutputStream.WriteAsync(data);
            }
            catch (HttpListenerException)
            {
                // The collector can time out or shut down before it receives the body.
            }
            catch (IOException)
            {
                // A disconnected loopback client must not stop the listener.
            }
        }
    }
}
