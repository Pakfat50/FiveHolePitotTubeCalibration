"""JDK 17以上でビルドして起動する。依存jarはオフラインでも指定できる。"""
import os
from pathlib import Path
import shutil
import subprocess
import sys


def main():
    root = Path(__file__).resolve().parent
    java_home = os.environ.get('JAVA_HOME')
    java = str(Path(java_home) / 'bin' / 'java') if java_home else shutil.which('java')
    if not java:
        raise RuntimeError('JDK 17以上を導入し、JAVA_HOMEまたはPATHを設定してください。')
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
