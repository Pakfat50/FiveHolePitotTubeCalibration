"""組込み用の共通C実装と、較正ごとに選べる係数ヘッダーを出力する。"""
import hashlib
from pathlib import Path
import re
import tempfile

import numpy as np

from log_catalog import calibration_name


def install(path, content):
    """同じ内容は再利用し、既存の別内容は上書きしない。"""
    try:
        stream = path.open('xb')
    except FileExistsError:
        return path.read_bytes() == content
    try:
        with stream:
            stream.write(content)
    except OSError:
        path.unlink(missing_ok=True)
        raise
    return True


def _header(symbol, rows, guard=None):
    guard = guard or f'AIRDATA_{symbol}_H'
    return (f'#ifndef {guard}\n#define {guard}\n#include "airdata.h"\n\n'
            f'static const AirDataCalibration {symbol} = {{{{\n{rows}}}}};\n\n#endif\n').encode('ascii')


def _dated_stem(csv_path):
    serial, _, date = Path(csv_path).stem.rpartition('_')
    try:
        serial, date = calibration_name(serial, date)
    except ValueError:
        return None
    return f'{serial}_{date}'


def export_c(directory, model, csv_path, *, replace=False):
    model = np.asarray(model, dtype='<f8')
    if model.shape != (10, 3) or not np.isfinite(model).all():
        raise ValueError('有限の10項×3列の係数が必要です。')
    with np.errstate(over='ignore', under='ignore'):
        single = model.astype(np.float32)
    if not np.isfinite(single).all() or np.any((model != 0) & (single == 0)):
        raise ValueError('floatの範囲外の係数があります。')

    directory.mkdir(exist_ok=True, parents=True)
    for name in ('airdata.h', 'airdata.c'):
        source = Path(__file__).with_name('c_templates') / name
        if not install(directory / name, source.read_bytes()):
            raise ValueError(f'{name} の内容が共通実装と異なります。既存ファイルを確認してください。')

    rows = ''.join('    {'+', '.join(f'{v:.8e}f' for v in row)+'},\n' for row in single)
    stem = _dated_stem(csv_path)
    if stem is not None:
        path = directory / f'{stem}.h'
        # ハイフンを含む型番もCの識別子に使えるようにする。
        identifier = stem
        if '-' in stem:
            suffix = hashlib.sha256(stem.encode('ascii')).hexdigest()[:8]
            identifier = f"{stem.replace('-', '_')}_{suffix}"
        header = _header(f'cal_{identifier}', rows)
        if not install(path, header):
            if not replace:
                raise FileExistsError(f'{path.name} は異なる係数で既に存在します。')
            with tempfile.TemporaryDirectory(dir=directory) as staging:
                staged = Path(staging) / path.name
                staged.write_bytes(header)
                staged.replace(path)
        return path

    digest = hashlib.sha256(model.tobytes()).hexdigest()
    match = re.fullmatch(r'cal_([0-9a-f]{4,64})', Path(csv_path).stem)
    prefix = match[1] if match else digest[:4]
    for extra in range(0, 65, 2):
        suffix = prefix + digest[:extra]
        path = directory / f'cal_{suffix}.h'
        if install(path, _header(f'cal_{suffix}', rows, f'AIRDATA_CAL_{suffix.upper()}_H')):
            return path
    raise FileExistsError('係数ヘッダーのファイル名が衝突しました。')
