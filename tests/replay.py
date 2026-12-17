"""End-to-end acceptance replay against a disposable instance, never a live rig."""
import gzip
import json
import os
import uuid
from datetime import datetime, timedelta, timezone
from time import monotonic
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from websockets.sync.client import connect

BASE = os.getenv('TEST_BASE', 'http://127.0.0.1:8080')
KEY = os.environ['CONTROL_CENTER_API_KEY']
GAME = {'title': 'Replay Circuit', 'executableName': 'replay-circuit.exe',
        'pid': 123, 'installPath': r'C:\Steam\steamapps\common\Replay Circuit\replay-circuit.exe'}


def api(path, batch=None, method=None, key=KEY):
    headers = {'X-API-Key': key}
    body = None
    if batch is not None:
        headers.update({'Content-Type': 'application/json', 'Content-Encoding': 'gzip'})
        body = gzip.compress(json.dumps(batch).encode())
    req = Request(BASE + '/api/v1/' + path, body, headers, method=method)
    with urlopen(req, timeout=45) as response:
        data = response.read()
        return json.loads(data) if data else None


def sample(t, i, ms):
    point = dict(recordedAt=(t + timedelta(seconds=i)).isoformat().replace('+00:00', 'Z'),
                 cpu_temp_tctl_c=69, cpu_util_pct=46, cpu_max_core_util_pct=85,
                 cpu_boost_clock_mhz=4750, cpu_package_power_w=92,
                 gpu_temp_edge_c=62, gpu_temp_hotspot_c=78, gpu_util_pct=96,
                 gpu_vram_used_mb=9000, gpu_vram_total_mb=16384, gpu_core_clock_mhz=2800,
                 gpu_mem_clock_mhz=2500, gpu_board_power_w=145, gpu_fan_rpm=1300,
                 ram_used_mb=12000, ram_total_mb=32768, topProcesses=[])
    if i < 360:
        point.update(game=GAME, current_fps=1000/ms, frametime_p99_ms=ms,
                     frameTimesMs=[ms] * int(1000/ms))
    if 100 <= i < 135:
        point['topProcesses'] = [dict(name='spike.exe', pid=222, path=r'C:\spike.exe',
                                      cpuPct=25, ramMb=100, gpuPct=0, vramMb=0)]
    return point


def replay(start, number, ms, normal):
    batch = {'batchId': str(uuid.uuid4()),
             'activeDriver': {'adrenalinVer': f'26.12.{number}', 'driverBuild': f'1.0.{number}'},
             'samples': [sample(start, i, ms) for i in range(372 if normal else 360)]}
    api('telemetry/ingest/batch', batch)
    api('telemetry/ingest/batch', batch)


def run():
    try:
        api('host/status', key='incorrect')
        raise AssertionError('Invalid key accepted')
    except HTTPError as failure:
        assert failure.code in (401, 403)
    assert not api('sessions') and not api('games'), 'Use an empty test database'
    now = datetime.now(timezone.utc).replace(microsecond=0)
    replay(now - timedelta(minutes=15), 1, 10, True)
    assert api('host/status')['status'] == 'ONLINE'
    first, = api('sessions')
    assert first['status'] == 'COMPLETED' and first['closeReason'] == 'NORMAL_EXIT'
    detail = api(f"sessions/{first['id']}")
    assert 340 <= len(detail['timeline']) <= 361
    energy = api(f"energy?sessionId={first['id']}")
    assert energy['seconds'] == 359
    assert abs(energy['cpuWh'] - 92 * 359 / 3600) < 1e-6
    assert abs(energy['gpuWh'] - 145 * 359 / 3600) < 1e-6
    assert detail['avgFps'] == 100 and detail['fps1PercentLow'] == 100
    assert detail['reportSummaryJson']['averageFps'] == 100
    assert detail['reportSummaryJson']['anomaliesDuringSession'] == 1
    assert 'frameTimesMs' not in detail['timeline'][0]
    assert detail['peakGpuTempC'] == 62 and detail['peakCpuTempC'] == 69
    spike, = [a for a in api('anomalies') if a['anomalyType'] == 'CPU_SPIKE']
    assert spike['sessionId'] == first['id'] and not spike['acknowledged']
    api(f"anomalies/{spike['id']}/ack", method='PATCH')
    assert next(a for a in api('anomalies') if a['id'] == spike['id'])['acknowledged']
    print('Passed: auth, GZIP replay, idempotency, timeline, FPS, 35s CPU spike and ack', flush=True)
    replay(now - timedelta(seconds=359), 2, 8, False)
    start = monotonic()
    with connect(BASE.replace('http', 'ws', 1) + '/ws/live') as ws:
        ws.send(KEY)
        assert json.loads(ws.recv(timeout=5))['status'] == 'ONLINE'
        while True:
            event = json.loads(ws.recv(timeout=28 - (monotonic() - start)))
            if event.get('type') == 'PC_OFFLINE':
                break
        assert event['status'] == 'OFFLINE'
        assert api('host/status')['status'] == 'OFFLINE'
        print(f'Passed: WS offline after {monotonic() - start:.1f}s', flush=True)
        # The orphan watchdog is independent of foreground client activity.
        try:
            while monotonic() - start < 67:
                ws.recv(timeout=67 - (monotonic() - start))
        except TimeoutError:
            pass
    second, old = api('sessions')
    assert old['id'] == first['id'] and second['closeReason'] == 'HOST_OFFLINE_TIMEOUT'
    assert abs(second['perfDeltaVsPrev'] - 25) < .01
    since = (now - timedelta(minutes=16)).isoformat().replace('+00:00', 'Z')
    assert api(f'energy?since={since}')['seconds'] == 371 + 359
    # A partial first bucket must exclude the interval into the first included
    # sample, even when later buckets are served from the summary table.
    cutoff = (now - timedelta(seconds=800)).isoformat().replace('+00:00', 'Z')
    partial = api(f'energy?since={cutoff}')
    assert partial['seconds'] == 271 + 359
    assert abs(partial['cpuWh'] - 92 * 630 / 3600) < 1e-6
    assert abs(partial['gpuWh'] - 145 * 630 / 3600) < 1e-6
    days = api('energy/daily?zone=America%2FSao_Paulo')
    assert sum(d['seconds'] for d in days) == 730
    assert abs(sum(d['cpuWh'] for d in days) - 730 * 92 / 3600) < 1e-6
    assert abs(sum(d['gpuWh'] for d in days) - 730 * 145 / 3600) < 1e-6
    assert len(api(f"drivers/comparison?gameId={first['gameId']}")) == 2
    assert len(api(f"sessions?driverId={first['driverVersionId']}")) == 1
    print('Passed: watchdog, driver comparison, weighted performance delta and filters')


if __name__ == '__main__':
    run()
