"""Test small multi-batch transitions against an empty, disposable API instance."""
from datetime import datetime, timedelta, timezone
import json
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from uuid import uuid4

from websockets.exceptions import ConnectionClosedError
from websockets.sync.client import connect

from replay import BASE, KEY, api, sample


def run():
    assert not api('games'), 'Use a fresh test instance'
    with connect(BASE.replace('http', 'ws', 1) + '/ws/live') as ws:
        ws.send('invalid')
        try:
            ws.recv(timeout=5)
        except ConnectionClosedError as error:
            assert error.rcvd.code == 1008
        else:
            raise AssertionError('WebSocket accepted an invalid key')
    start = datetime.now(timezone.utc) - timedelta(minutes=10)
    driver = {'adrenalinVer': '26.12.1', 'driverBuild': '1.0.1'}

    def send(points):
        return api('telemetry/ingest/batch', {'batchId': str(uuid4()), 'activeDriver': driver, 'samples': points})

    send([])
    assert api('host/status')['status'] == 'ONLINE'
    for i in range(0, 390, 2):
        pair = []
        for j in (i, i + 1):
            point = sample(start, j, 10)
            if 8 <= j < 24 or 75 <= j < 82:
                point.pop('game')
                point.pop('current_fps')
                point['frameTimesMs'] = []
            if j == 150:
                # Keep mean frame time at 10ms while introducing a single 55ms hitch.
                point['frameTimesMs'] = [55] + [5] * 9 + [10] * 90
            pair.append(point)
        send(pair)
        if i == 100:
            assert not api('sessions'), 'Launcher or in-progress session leaked into history'
    completed, = api('sessions')
    assert completed['durationSeconds'] == 336
    assert completed['anomalyCount'] == 1
    assert completed['stutterFrames'] == 1 and completed['worstFrameMs'] == 55
    assert completed['gpuBoundPct'] == 100 and completed['cpuBoundPct'] == 0
    assert abs(completed['fpsPerWatt'] - 100/237) < 1e-6
    detail = api(f"sessions/{completed['id']}")
    assert detail['records']['avgFps'] == 100 and detail['records']['sessions'] == 1
    assert any(row['recordedAt'] == completed['worstFrameAt'] for row in detail['timeline'])
    spike, = api('anomalies')
    assert spike['peakCpuPct'] == 25 and spike['durationSeconds'] == 30
    assert spike['pid'] == 222
    def put(path, payload):
        req = Request(BASE + '/api/v1/' + path, data=json.dumps(payload).encode(), method='PUT',
                      headers={'Content-Type': 'application/json', 'X-API-Key': KEY})
        with urlopen(req) as response:
            assert response.status == 200

    game, = api('games')
    image = 'data:image/jpeg;base64,/9j/2Q=='
    put(f"games/{game['id']}/steam-cover", {'coverImage': image})
    assert api('games?artwork=true')[0]['coverImage'] == image
    put(f"games/{game['id']}", {'title': 'Custom name', 'coverImage': None})
    put(f"games/{game['id']}/steam-cover", {'coverImage': image})
    assert api('sessions')[0]['gameTitle'] == 'Custom name'
    assert api('sessions')[0]['coverImage'] is None
    weeks = api('stats/weekly?zone=America%2FSao_Paulo')
    assert len(weeks) == 8 and sum(w['seconds'] for w in weeks) == 336
    assert any(w['avgFps'] == 100 for w in weeks)
    assert not any(w['seconds'] for w in api('stats/weekly?gameId=99999'))
    limits = api('settings/thermal')
    try:
        put('settings/thermal', {**limits, 'cpu': 250})
        raise AssertionError('Invalid threshold accepted')
    except HTTPError as err:
        assert err.code == 400
    put('settings/thermal', {**limits, 'cpu': 65})
    send([sample(start, 401, 10), sample(start, 402, 10)])
    assert len([a for a in api('anomalies') if a['type'] == 'THERMAL']) == 1
    for i in range(410, 430):
        reading = sample(start, i, 10)
        reading.update(cpu_max_core_util_pct=98, cpu_temp_tctl_c=89 if i >= 420 else 72,
                       cpu_boost_clock_mhz=3500 if i >= 420 else 4500)
        if i == 410:
            reading['hardwareHealth'] = {'drives':[{'model':'Test SSD','temperature':42}], 'events':[]}
        send([reading])
    for hours in [24,168,720]:
        health = api(f'health/hardware?hours={hours}')
        assert health['scan']['report']['drives'][0]['temperature'] == 42
        assert max(row['cpu'] for row in health['trends']) == 89
        event, = health['throttling']
        assert event['anomalyType'] == 'CPU_THROTTLE' and event['details']['baselineMhz'] == 4500
    print('Passed: hardware snapshots, trends, cross-batch CPU throttling and cooldown')
    print('Passed: game metadata, artwork preferences, weekly statistics, thermal thresholds')
    print('Passed: WS rejection, heartbeat, launcher discard, cooldown recovery and cross-batch detection')


if __name__ == '__main__':
    run()
