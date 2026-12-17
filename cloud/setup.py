"""Run in Ubuntu as root. Credentials never enter the Windows project directory."""
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import hashlib


def digest(data):
    return hashlib.sha256(data).hexdigest()

ROOT = Path(__file__).resolve().parent
STORE = Path('/etc/pc-center-cloud')
CONFIG = STORE / 'config.json'


def worker_config(config, bindings):
    reader = digest(bytes.fromhex(config['key']))
    return {
        'name': 'pc-center-summary', 'main': 'worker.js', 'compatibility_date': '2026-06-01',
        'workers_dev': True, 'preview_urls': False,
        'assets': {'directory': './public', 'run_worker_first': ['/snapshot']},
        'vars': {'READ_HASH': digest(reader.encode()), 'WRITE_HASH': digest(config['writer'].encode())},
        'd1_databases': bindings,
    }


def save(config):
    tmp = CONFIG.with_suffix('.tmp')
    tmp.write_text(json.dumps(config))
    tmp.replace(CONFIG)


def prepare(config):
    env = dict(line.split('=', 1) for line in (ROOT.parent / '.env').read_text().splitlines() if '=' in line)
    for field in ['BIND_IP', 'CONTROL_CENTER_API_KEY']:
        config[field] = env[field].strip().strip('"').strip("'")
    hostname = env.get('TAILSCALE_HOSTNAME', '').strip().strip('"').strip("'")
    if not re.fullmatch(r'[a-z0-9-]+\.[a-z0-9-]+\.ts\.net', hostname):
        raise SystemExit('Set TAILSCALE_HOSTNAME in .env to the private Tailscale DNS name')
    config['TAILSCALE_HOSTNAME'] = hostname
    if not CONFIG.exists():
        config.update(key=secrets.token_hex(32), writer=secrets.token_hex(32))
    target = ROOT / 'wrangler.json'
    previous = json.loads(target.read_text()) if target.exists() else {}
    save(config)
    target.write_text(json.dumps(worker_config(config, previous.get('d1_databases', [])), indent=2) + '\n')
    print('Worker configuration ready. Only verifier hashes are in wrangler.json.')


def enable(config, url):
    if not re.fullmatch(r'https://pc-center-summary\.[a-z0-9-]+\.workers\.dev', url):
        raise SystemExit('Use the deployed workers.dev URL, without a trailing slash')
    config['url'] = url
    save(config)
    run = lambda *cmd: subprocess.run(cmd, check=True)
    run('install', '-m', '755', ROOT / 'sync.py', '/usr/local/bin/pc-center-cloud.py')
    for suffix in ('service', 'timer'):
        run('install', '-m', '644', ROOT / ('pc-center-cloud.' + suffix), '/etc/systemd/system/')
    run('systemctl', 'daemon-reload')
    run('systemctl', 'enable', '--now', 'pc-center-cloud.timer')
    run('systemctl', 'start', 'pc-center-cloud.service')
    print('Sync enabled. Run the key command privately to unlock the dashboard.')


if __name__ == '__main__':
    if os.geteuid():
        raise SystemExit('Run as root in Ubuntu')
    os.umask(0o077)
    STORE.mkdir(mode=0o700, exist_ok=True)
    config = json.loads(CONFIG.read_text()) if CONFIG.exists() else {}
    match sys.argv[1:]:
        case ['prepare']:
            prepare(config)
        case ['enable', url] if config:
            enable(config, url.rstrip('/'))
        case ['key'] if config:
            print(config['key'])
        case _:
            raise SystemExit('Usage: setup.py prepare | enable URL | key')
