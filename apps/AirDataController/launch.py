"""JDK 17以上でビルドして起動する。依存jarはオフラインでも指定できる。"""
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys


def java_candidates(root):
    binary = 'java.exe' if os.name == 'nt' else 'java'
    if home := os.environ.get('JAVA_HOME'):
        yield Path(home) / 'bin' / binary
    yield root / 'jdk' / 'bin' / binary
    yield from sorted((root / 'jdk').glob(f'*/bin/{binary}'))
    if os.name == 'nt':
        yield from sorted((Path.home() / '.jdks').glob('*/bin/java.exe'))
    for directory in os.get_exec_path():
        if directory:
            yield Path(directory.strip('"')) / binary
    if os.name == 'nt':
        for variable in ('ProgramW6432', 'ProgramFiles', 'ProgramFiles(x86)'):
            if base := os.environ.get(variable):
                for vendor in ('Java', 'Eclipse Adoptium', 'Microsoft', 'Amazon Corretto',
                               'BellSoft', 'Zulu'):
                    yield from sorted((Path(base) / vendor).glob('*/bin/java.exe'))


def find_java(root):
    seen = set()
    for candidate in java_candidates(root):
        if candidate in seen or not candidate.is_file():
            continue
        seen.add(candidate)
        try:
            probe = subprocess.run(
                [candidate, '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-version'],
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=10,
            )
        except (OSError, subprocess.TimeoutExpired):
            continue
        version = re.search(rb'^javac (\d+)', probe.stdout, re.MULTILINE)
        if probe.returncode == 0 and version and int(version[1]) >= 17:
            return candidate.absolute()
    return None


def setup_java(root):
    if java := find_java(root):
        return java

    offline_help = (f'オフラインの場合はWindows用JDK 17以上のZIPを {root / "jdk"} '
                    'に展開し、start.bat を再実行してください。')
    winget = shutil.which('winget') if os.name == 'nt' else None
    if winget:
        print('JDKが見つからないため、WinGetでEclipse Temurin JDK 21を導入します。', flush=True)
        result = subprocess.run([
            winget, 'install', '--id', 'EclipseAdoptium.Temurin.21.JDK', '--exact',
            '--source', 'winget', '--accept-source-agreements', '--accept-package-agreements',
        ])
        if java := find_java(root):
            return java
        raise RuntimeError(f'WinGet実行後もJDKを検出できません（終了コード {result.returncode}）。'
                           '上のWinGetのメッセージを確認してください。\n' + offline_help)
    reason = 'WinGetが利用できません。' if os.name == 'nt' else 'JDK 17以上を導入してください。'
    raise RuntimeError('JDK 17以上が見つかりません。' + reason
                       + ('\n' + offline_help if os.name == 'nt' else ''))


def main():
    root = Path(__file__).resolve().parent
    java = setup_java(root)
    jar = Path(os.environ.get('AIRDATA_SERIAL_JAR', str(root / 'lib' / 'jSerialComm-2.11.0.jar')))
    if not jar.is_file():
        raise RuntimeError(f'jSerialComm-2.11.0.jarを配置してください\n{jar}\nREADME.mdを参照してください。')
    build = Path.home() / '.fivehole-calibration' / 'build'
    build.mkdir(parents=True, exist_ok=True)
    sources = sorted(str(p) for p in root.glob('*.java'))
    subprocess.run([java, '-m', 'jdk.compiler/com.sun.tools.javac.Main', '-encoding', 'UTF-8', '-cp', str(jar), '-d', str(build), *sources], check=True)
    data = root.parents[1] / 'data'
    return subprocess.call(
        [java, f'-Dairdata.python={sys.executable}', f'-Dairdata.data={data}',
         '-cp', str(build) + os.pathsep + str(jar), 'AirDataController', *sys.argv[1:]],
        cwd=root,
    )


if __name__ == '__main__':
    try:
        sys.exit(main())
    except Exception as exc:
        print(exc, file=sys.stderr)
        try:
            import tkinter.messagebox
            tkinter.messagebox.showerror('AirDataController 起動エラー', str(exc))
        except Exception:
            pass
        sys.exit(1)
