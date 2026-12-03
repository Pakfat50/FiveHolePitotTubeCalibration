"""Controllerがシリアル・較正日で整理したログを検索する。"""
from datetime import datetime
from pathlib import Path
import re

DATA_ROOT = Path(__file__).resolve().parents[2] / "data"
LOG_ROOT = DATA_ROOT / "logs"
COEFFICIENT_ROOT = DATA_ROOT / "coefficients"


def calibration_name(serial, date):
    serial, date = serial.strip(), date.strip()
    if (re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}", serial) is None
            or re.fullmatch(r"CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]", serial, re.IGNORECASE)):
        raise ValueError("シリアルは半角英数字・ハイフン・アンダースコアで入力してください。")
    if re.fullmatch(r"[0-9]{8}", date) is None:
        raise ValueError("較正日を YYYYMMDD で入力してください。")
    datetime.strptime(date, "%Y%m%d")
    return serial, date


def serials(root):
    if not root.is_dir():
        return []
    return sorted(path.name for path in root.iterdir() if path.is_dir())


def calibration_dates(root, serial):
    dates = []
    for folder in (root / serial).iterdir():
        if not folder.is_dir() or re.fullmatch(r"[0-9]{8}", folder.name) is None:
            continue
        try:
            datetime.strptime(folder.name, "%Y%m%d")
        except ValueError:
            continue
        dates.append(folder.name)
    return sorted(dates, reverse=True)


def registered_logs(root, serial, date):
    """指定日のCSVと基準動圧 [Pa] を、動圧の昇順で返す。"""
    folder = root / serial / date
    pattern = re.compile(
        rf"{re.escape(serial)}_([0-9]{{1,12}}(?:\.[0-9]{{1,12}})?)_{re.escape(date)}\.csv",
        re.IGNORECASE,
    )
    records = {}
    for path in folder.iterdir():
        match = pattern.fullmatch(path.name)
        if not path.is_file() or match is None:
            continue
        pressure = float(match[1])
        if pressure <= 0:
            continue
        if pressure in records:
            raise ValueError(f"基準動圧 {pressure:g} Pa のCSVが重複しています。")
        records[pressure] = path
    return [(records[pressure], pressure) for pressure in sorted(records)]
