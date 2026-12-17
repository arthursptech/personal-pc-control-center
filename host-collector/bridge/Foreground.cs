using System.Diagnostics;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using Microsoft.Win32.SafeHandles;

namespace PCControlCenter;

internal sealed class Foreground
{
    private const string PipeName = "PCControlCenter.Foreground";
    private sealed record Reading(int Pid, uint Session, long Timestamp);
    private Reading? last;

    public int Pid
    {
        get
        {
            var reading = Volatile.Read(ref last);
            return reading is not null && reading.Session == WTSGetActiveConsoleSessionId()
                && Stopwatch.GetElapsedTime(reading.Timestamp) < TimeSpan.FromSeconds(3) ? reading.Pid : 0;
        }
    }

    public async Task ReceiveAsync()
    {
        var acl = new PipeSecurity();
        using var owner = WindowsIdentity.GetCurrent();
        acl.AddAccessRule(new PipeAccessRule(owner.User!, PipeAccessRights.FullControl, AccessControlType.Allow));
        // PipeDirection.Out opens with GENERIC_WRITE. PipeAccessRights.Write alone
        // omits READ_CONTROL and FILE_APPEND_DATA (CreateNewInstance for pipes).
        // The server owns the only instance and accepts only active-console PIDs.
        const PipeAccessRights clientWrite = PipeAccessRights.Write | PipeAccessRights.ReadPermissions
            | PipeAccessRights.CreateNewInstance | PipeAccessRights.Synchronize;
        acl.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.InteractiveSid, null),
            clientWrite, AccessControlType.Allow));
        using var pipe = NamedPipeServerStreamAcl.Create(PipeName, PipeDirection.In, 1, PipeTransmissionMode.Byte,
            PipeOptions.Asynchronous | PipeOptions.FirstPipeInstance, sizeof(int), 0, acl);
        var bytes = new byte[sizeof(int)];
        while (true)
        {
            await pipe.WaitForConnectionAsync();
            try
            {
                using var timeout = new CancellationTokenSource(TimeSpan.FromMilliseconds(200));
                if (GetNamedPipeClientSessionId(pipe.SafePipeHandle, out uint session)
                    && session == WTSGetActiveConsoleSessionId())
                {
                    await pipe.ReadExactlyAsync(bytes, timeout.Token);
                    int pid = BitConverter.ToInt32(bytes);
                    if (pid == 0 || (pid > 0 && ProcessIdToSessionId(pid, out uint processSession) && processSession == session))
                    {
                        Volatile.Write(ref last, new Reading(pid, session, Stopwatch.GetTimestamp()));
                    }
                }
            }
            catch (Exception failure) when (failure is IOException or OperationCanceledException)
            {
                // Ignore partial messages and wait for the next interactive report.
            }
            finally
            {
                pipe.Disconnect();
            }
        }
    }

    public static async Task ReportAsync()
    {
        using var timer = new PeriodicTimer(TimeSpan.FromSeconds(1));
        do
        {
            GetWindowThreadProcessId(GetForegroundWindow(), out int pid);
            try
            {
                using var pipe = new NamedPipeClientStream(".", PipeName, PipeDirection.Out, PipeOptions.Asynchronous);
                await pipe.ConnectAsync(250);
                await pipe.WriteAsync(BitConverter.GetBytes(pid));
            }
            catch (Exception failure) when (failure is IOException or TimeoutException or UnauthorizedAccessException)
            {
                // The boot service may be starting or restarting; try again next second.
            }
        } while (await timer.WaitForNextTickAsync());
    }

    [DllImport("user32.dll")]
    private static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr window, out int processId);

    [DllImport("kernel32.dll")]
    private static extern uint WTSGetActiveConsoleSessionId();

    [DllImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool ProcessIdToSessionId(int processId, out uint sessionId);

    [DllImport("kernel32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetNamedPipeClientSessionId(SafePipeHandle pipe, out uint sessionId);
}
