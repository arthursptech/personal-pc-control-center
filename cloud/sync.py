"""Send only an authenticated, encrypted, bounded summary to our Worker."""
import ipaddress
import json
import os
from pathlib import Path
import re
from datetime import datetime, timezone
from urllib.request import Request, build_opener, HTTPRedirectHandler, ProxyHandler
from cryptography.hazmat.primitives.ciphers.aead import AESGCM


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


http = build_opener(NoRedirect, ProxyHandler({}))
http.addheaders = [('User-Agent', 'PCControlCenter-Sync/1.0')]


def snapshot(config):
    ip = ipaddress.IPv4Address(config['BIND_IP'])
    if ip not in ipaddress.ip_network('100.64.0.0/10') and not ip.is_loopback:
        raise ValueError('Expected local Tailscale address')

    def get(path):
        req = Request(f'http://{ip}:8080/api/v1/{path}', headers={'X-API-Key': config['CONTROL_CENTER_API_KEY']})
        with http.open(req, timeout=10) as response:
            return json.load(response)

    def select(row, fields):
        return {f: row.get(f) for f in fields.split()}

    host = get('host/status')
    health = get('health/hardware?hours=24')
    scan = health['scan']
    drives = (scan.get('report') or {}).get('drives') or []
    return {
        'live': f"https://{config['TAILSCALE_HOSTNAME']}/",
        'synced': datetime.now(timezone.utc).isoformat(),
        'host': select(host, 'status lastSeenAt'),
        'sensors': select(host.get('lastSnapshot') or {}, 'recordedAt cpu_temp_tctl_c gpu_temp_edge_c gpu_temp_hotspot_c'),
        'trends': [select(t, 'recordedAt cpu gpu hotspot cpuAvg gpuAvg hotspotAvg')
                   for t in health['trends'][-145:]],
        'scan': scan.get('recordedAt'),
        'drives': [select(d, 'model status temperature remaining wear hours mediaErrors') for d in drives[:16]],
        'days': [select(d, 'day seconds cpuWh gpuWh') for d in get('energy/daily?zone=America%2FSao_Paulo')[-31:]],
        'sessions': [select(s, 'gameId gameTitle startedAt durationSeconds avgFps fps1PercentLow stutterFrames adrenalinVer')
                     for s in get('sessions?size=50')],
    }


def encrypt(summary, key):
    nonce = os.urandom(12)
    data = json.dumps(summary, separators=(',', ':'), ensure_ascii=False, allow_nan=False).encode()
    return nonce + AESGCM(bytes.fromhex(key)).encrypt(nonce, data, None)


def upload(config):
    url = config['url']
    if not re.fullmatch(r'https://pc-center-summary\.[a-z0-9-]+\.workers\.dev', url):
        raise ValueError('Invalid Worker URL')
    payload = encrypt(snapshot(config), config['key'])
    if len(payload) > 128 * 1024:
        raise ValueError('Summary exceeds size limit')
    req = Request(url + '/snapshot', data=payload, method='PUT', headers={
        'Authorization': 'Bearer ' + config['writer'], 'Content-Type': 'application/octet-stream'})
    with http.open(req, timeout=15) as response:
        if response.status != 204:
            raise RuntimeError('Upload was not accepted')


if __name__ == '__main__':
    upload(json.loads(Path(os.environ['CREDENTIALS_DIRECTORY'], 'config').read_text()))
