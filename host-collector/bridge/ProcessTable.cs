using System.ComponentModel;
using System.Diagnostics;
using System.Management;

namespace PCControlCenter;

internal record ProcessReading(string Name, int Pid, string? Path, long StartedAt,
    double? CpuPct, double? RamMb, double? GpuPct, double? VramMb, bool Graphics);

internal sealed class ProcessTable
{
    private const double MiB = 1024 * 1024;
    private readonly record struct CpuTime(long Start, TimeSpan Total, long Timestamp);
    private Dictionary<int, CpuTime> previous = [];

    public ProcessReading[] Read(int foregroundPid)
    {
        var engine = GpuCounters("GPUEngine", "UtilizationPercentage", Math.Max);
        var memory = GpuCounters("GPUProcessMemory", "DedicatedUsage", (left, right) => left + right);
        Dictionary<int, CpuTime> current = [];
        List<ProcessReading> rows = [];
        foreach (var process in Process.GetProcesses())
        {
            using (process)
            {
                if (process.Id == 0)
                {
                    continue;
                }
                try
                {
                    var start = TryRead(() => process.StartTime.ToUniversalTime().Ticks) ?? 0;
                    var total = TryRead(() => process.TotalProcessorTime);
                    double? cpu = null;
                    if (total is TimeSpan duration && start > 0)
                    {
                        var time = new CpuTime(start, duration, Stopwatch.GetTimestamp());
                        current[process.Id] = time;
                        if (previous.TryGetValue(process.Id, out var old) && old.Start == time.Start)
                        {
                            double elapsed = Stopwatch.GetElapsedTime(old.Timestamp, time.Timestamp).TotalSeconds;
                            cpu = Math.Clamp(100 * (time.Total - old.Total).TotalSeconds
                                / (elapsed * Environment.ProcessorCount), 0, 100);
                        }
                    }
                    string? path = TryReadPath(process);
                    string name = path is null ? process.ProcessName : System.IO.Path.GetFileName(path);
                    if (!name.EndsWith(".exe", StringComparison.OrdinalIgnoreCase))
                    {
                        name += ".exe";
                    }
                    double? vram = Value(memory, process.Id) / MiB;
                    bool graphics = process.Id == foregroundPid && vram > 1500
                        && TryRead(() => process.Modules.Cast<ProcessModule>().Any(IsGraphicsModule)) == true;
                    rows.Add(new(name, process.Id, path, start, cpu, TryRead(() => process.WorkingSet64) / MiB,
                        Value(engine, process.Id), vram, graphics));
                }
                catch (Exception failure) when (failure is Win32Exception or InvalidOperationException)
                {
                    // It may have exited during enumeration; the next snapshot will omit it.
                }
            }
        }
        previous = current;
        return [.. rows];
    }

    private static bool IsGraphicsModule(ProcessModule module) => module.ModuleName.ToLowerInvariant() is
        "d3d9.dll" or "d3d10.dll" or "d3d10_1.dll" or "d3d11.dll" or "d3d12.dll" or "vulkan-1.dll";

    private static T? TryRead<T>(Func<T> read) where T : struct
    {
        try
        {
            return read();
        }
        catch (Exception failure) when (failure is Win32Exception or InvalidOperationException or NotSupportedException)
        {
            return null;
        }
    }

    private static string? TryReadPath(Process process)
    {
        try
        {
            return process.MainModule?.FileName;
        }
        catch (Exception failure) when (failure is Win32Exception or InvalidOperationException or NotSupportedException)
        {
            return null;
        }
    }

    private static double? Value(Dictionary<int, double>? values, int pid) =>
        values is null ? null : values.GetValueOrDefault(pid);

    private static Dictionary<int, double>? GpuCounters(string suffix, string field, Func<double, double, double> merge)
    {
        Dictionary<int, double> values = [];
        try
        {
            var options = new System.Management.EnumerationOptions
                { Timeout = TimeSpan.FromMilliseconds(750), ReturnImmediately = true };
            using var search = new ManagementObjectSearcher(new ManagementScope("root\\cimv2"),
                new ObjectQuery($"SELECT Name, {field} FROM Win32_PerfFormattedData_GPUPerformanceCounters_{suffix}"), options);
            using var results = search.Get();
            foreach (ManagementObject item in results)
            {
                using (item)
                {
                    if (item["Name"] is not string name || !name.StartsWith("pid_", StringComparison.Ordinal))
                    {
                        continue;
                    }
                    int end = name.IndexOf('_', 4);
                    if (end >= 0 && int.TryParse(name.AsSpan(4, end - 4), out int pid))
                    {
                        double value = Convert.ToDouble(item[field]);
                        values[pid] = values.TryGetValue(pid, out double old) ? merge(old, value) : value;
                    }
                }
            }
            return values;
        }
        catch (Exception failure) when (failure is ManagementException or System.Runtime.InteropServices.COMException)
        {
            return null;
        }
    }
}
