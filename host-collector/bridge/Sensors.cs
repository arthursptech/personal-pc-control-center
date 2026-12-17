using LibreHardwareMonitor.Hardware;

namespace PCControlCenter;

internal sealed class Sensors : IDisposable
{
    private readonly Computer computer = new() { IsCpuEnabled = true, IsGpuEnabled = true, IsMemoryEnabled = true };

    public Sensors() => computer.Open();

    public Dictionary<string, object?> Read()
    {
        foreach (var hardware in computer.Hardware)
        {
            Update(hardware);
        }

        var cpu = computer.Hardware.FirstOrDefault(device => device.HardwareType == HardwareType.Cpu);
        var gpu = computer.Hardware.Where(device => device.HardwareType == HardwareType.GpuAmd)
            .OrderByDescending(device => device.Name.Contains("9060 XT", StringComparison.OrdinalIgnoreCase))
            .FirstOrDefault();
        var ram = computer.Hardware.FirstOrDefault(device => device.HardwareType == HardwareType.Memory
            && device.Sensors.Any(sensor => sensor.Name == "Memory Used"));
        float? used = Find(ram, SensorType.Data, "Memory Used");
        float? free = Find(ram, SensorType.Data, "Memory Available");
        float? cpuTemperature = Find(cpu, SensorType.Temperature, "Core (Tctl)", "Core (Tctl/Tdie)");

        return new()
        {
            // LibreHardwareMonitor can report zero when the privileged Ryzen sensor cannot be read.
            ["cpu_temp_tctl_c"] = cpuTemperature > 0 ? cpuTemperature : null,
            ["cpu_util_pct"] = Find(cpu, SensorType.Load, "CPU Total"),
            ["cpu_max_core_util_pct"] = Find(cpu, SensorType.Load, "CPU Core Max"),
            ["cpu_boost_clock_mhz"] = cpu?.Sensors.Where(sensor => sensor.SensorType == SensorType.Clock
                    && sensor.Name.StartsWith("Core #", StringComparison.Ordinal) && !sensor.Name.EndsWith(" (Effective)"))
                .Select(Finite).Max(),
            ["cpu_package_power_w"] = Find(cpu, SensorType.Power, "Package"),
            ["gpu_temp_edge_c"] = Find(gpu, SensorType.Temperature, "GPU Core"),
            ["gpu_temp_hotspot_c"] = Find(gpu, SensorType.Temperature, "GPU Hot Spot"),
            ["gpu_util_pct"] = Find(gpu, SensorType.Load, "GPU Core", "D3D 3D"),
            ["gpu_vram_used_mb"] = Find(gpu, SensorType.SmallData, "GPU Memory Used", "D3D Dedicated Memory Used"),
            ["gpu_vram_total_mb"] = Find(gpu, SensorType.SmallData, "GPU Memory Total", "D3D Dedicated Memory Total"),
            ["gpu_core_clock_mhz"] = Find(gpu, SensorType.Clock, "GPU Core"),
            ["gpu_mem_clock_mhz"] = Find(gpu, SensorType.Clock, "GPU Memory"),
            ["gpu_board_power_w"] = Find(gpu, SensorType.Power, "GPU Package"),
            ["gpu_fan_rpm"] = Find(gpu, SensorType.Fan, "GPU Fan"),
            ["ram_used_mb"] = used * 1024,
            ["ram_total_mb"] = (used + free) * 1024
        };
    }

    private static void Update(IHardware hardware)
    {
        hardware.Update();
        foreach (var subhardware in hardware.SubHardware)
        {
            Update(subhardware);
        }
    }

    private static float? Find(IHardware? hardware, SensorType type, params string[] names)
    {
        foreach (string name in names)
        {
            var sensor = hardware?.Sensors.FirstOrDefault(sensor => sensor.SensorType == type && sensor.Name == name);
            if (sensor is not null && Finite(sensor) is float value)
            {
                return value;
            }
        }
        return null;
    }

    private static float? Finite(ISensor sensor) =>
        sensor.Value is float value && float.IsFinite(value) ? value : null;

    public void Dispose() => computer.Close();
}
