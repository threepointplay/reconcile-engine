"""Assemble from verified, local Windows x64 inputs. Never package a working data directory."""

import hashlib
import io
import os
import re
import shutil
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TOOLS = ROOT / ".tools"
BUILD = TOOLS / "standalone"
VERSION = "4.2.0-rc.1"
NAME = f"Clerklet-{VERSION}-windows-x64"
PG = TOOLS / "postgresql-17.12-4.zip"
JDK = TOOLS / "jdk21/jdk21.0.13_1"
PYTHON = TOOLS / "python/cpython-3.12.16-windows-x86_64-none"
PACKAGES = ROOT / ".venv/Lib/site-packages"
NUGET = TOOLS / "v41-nuget"


def digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def postgres(runtime: Path, notices: Path) -> None:
    if digest(PG) != "a8cc32b7b87f849fe02f53a07a08f5f3fea1941bd607d347f1454e0502806a08":
        raise ValueError("Unexpected EDB archive")
    tools = {"postgres", "pg_ctl", "initdb", "psql", "createdb", "pg_dump", "pg_restore"}
    with zipfile.ZipFile(PG) as archive:
        for name in archive.namelist():
            path = Path(name).relative_to("pgsql")
            if not path.suffix or name.endswith("/"):
                continue
            if path.name in {"commandlinetools_3rd_party_licenses.txt", "server_license.txt"}:
                target = notices / path.name
            elif (
                path.parts[0] == "bin"
                and (
                    (path.suffix == ".exe" and path.stem in tools)
                    or (
                        path.suffix == ".dll"
                        and not path.name.startswith(
                            ("wx", "test", "libecpg", "libpgtypes", "libcurl", "icutu", "icuio")
                        )
                    )
                )
                or (
                    path.parts[0] == "lib"
                    and path.suffix == ".dll"
                    and (
                        "_and_" in path.name
                        or path.stem in {"plpgsql", "dict_snowball", "libpqwalreceiver"}
                    )
                )
            ):
                target = runtime / "postgres" / path
            else:
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(archive.read(name))

        for name in archive.namelist():
            if not name.startswith("pgsql/share/") or name.endswith("/"):
                continue
            path = Path(name).relative_to("pgsql")
            if path.parts[1] in {"doc", "locale"}:
                continue
            if path.parts[1] == "extension" and not path.name.startswith("plpgsql"):
                continue
            target = runtime / "postgres" / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(archive.read(name))
    for dll in ("msvcp140.dll", "vcruntime140.dll", "vcruntime140_1.dll"):
        shutil.copyfile(JDK / "bin" / dll, runtime / "postgres/bin" / dll)


def python(runtime: Path, notices: Path) -> None:
    home = runtime / "python"
    home.mkdir()
    for name in (
        "python.exe",
        "python3.dll",
        "python312.dll",
        "vcruntime140.dll",
        "vcruntime140_1.dll",
    ):
        shutil.copyfile(PYTHON / name, home / name)
    shutil.copyfile(PYTHON / "LICENSE.txt", notices / "Python.txt")
    shutil.copytree(
        PYTHON / "DLLs",
        home / "DLLs",
        ignore=shutil.ignore_patterns(
            "*test*", "tk*", "tcl*", "_tk*", "*sqlite*", "winsound*", "_msi*"
        ),
    )
    shutil.copytree(
        PYTHON / "Lib",
        home / "Lib",
        ignore=shutil.ignore_patterns(
            "__pycache__",
            "*.pyc",
            "test",
            "tests",
            "site-packages",
            "tkinter",
            "idlelib",
            "turtledemo",
            "ensurepip",
            "venv",
            "lib2to3",
            "distutils",
            "unittest/test",
        ),
    )
    site = home / "Lib/site-packages"
    for name, version in re.findall(
        r"^(\w+)==([\d.]+)", (ROOT / "deploy/processor-requirements.txt").read_text(), re.M
    ):
        dist = PACKAGES / f"{name}-{version}.dist-info"
        if not dist.exists():
            raise ValueError(f"Missing locked dependency {name} {version}")
        (site / dist.name).mkdir(parents=True)
        shutil.copyfile(dist / "METADATA", site / dist.name / "METADATA")
        shutil.copytree(
            PACKAGES / name,
            site / name,
            ignore=shutil.ignore_patterns(
                "__pycache__", "*.pyc", "*.pyi", "*.c", "tests", "testing"
            ),
        )
        for license_file in dist.rglob("*"):
            if license_file.is_file() and license_file.name.upper().startswith(
                ("LICENSE", "COPYING", "NOTICE")
            ):
                shutil.copyfile(license_file, notices / f"{name}-{version}-{license_file.stem}.txt")
    shutil.copyfile(PACKAGES / "_duckdb.cp312-win_amd64.pyd", site / "_duckdb.cp312-win_amd64.pyd")
    shutil.copyfile(JDK / "bin/msvcp140.dll", home / "msvcp140.dll")
    shutil.copytree(
        ROOT / "src/reconcile_engine",
        site / "reconcile_engine",
        ignore=shutil.ignore_patterns("__pycache__", "*.pyc", "cli.py"),
    )
    shutil.copyfile(ROOT / "deploy/standalone/processor.py", site / "processor.py")


def licenses(runtime: Path, notices: Path) -> None:
    for package, filename in (
        ("netcore", "LICENSE.TXT"),
        ("netcore", "THIRD-PARTY-NOTICES.TXT"),
        ("windowsdesktop", "LICENSE"),
    ):
        pack = NUGET / f"microsoft.{package}.app.runtime.win-x64/10.0.16"
        shutil.copyfile(pack / filename, notices / f"{package}-{filename}")
    for name in (
        "ADDITIONAL_LICENSE_INFO",
        "ASSEMBLY_EXCEPTION",
        "LICENSE",
        "release",
        "commitId.txt",
    ):
        shutil.copyfile(JDK / name, notices / f"Corretto-{name}")
    with (
        zipfile.ZipFile(runtime / "workspace.jar") as backend,
        (notices / "Java.txt").open("wb") as f,
    ):
        for entry in sorted(backend.namelist()):
            if entry.startswith("BOOT-INF/lib/") and entry.endswith(".jar"):
                f.write(f"\n\n{entry}\n".encode())
                with zipfile.ZipFile(io.BytesIO(backend.read(entry))) as library:
                    for part in library.namelist():
                        if re.fullmatch(r"(META-INF/)?(LICENSE|NOTICE|COPYING)[^/]*", part, re.I):
                            f.write(library.read(part) + b"\n")


def assemble(bundle: Path) -> None:
    if (
        digest(TOOLS / "jdk21.zip")
        != "e91d8d38fe7af1e13ddde5c65d6c0cdd62d68fe091e9003464f5b45c422fb683"
    ):
        raise ValueError("Unexpected Corretto archive")
    if len(list((ROOT / "backend/src/main/resources/db/migration").glob("V*.sql"))) != 8:
        raise ValueError("Update and test the launcher's pre-upgrade schema check")
    bundle.mkdir(parents=True)
    runtime = bundle / "runtime"
    notices = runtime / "notices"
    notices.mkdir(parents=True)
    shutil.copyfile(BUILD / "publish/Clerklet.exe", bundle / "Clerklet.exe")
    shutil.copyfile(ROOT / "backend/target/workspace.jar", runtime / "workspace.jar")
    web = ROOT / "frontend/dist/workspace"
    shutil.copytree(web / "browser", runtime / "ui", ignore=shutil.ignore_patterns("*.map"))
    index = runtime / "ui/index.html"
    tags = '<meta name="clerklet-desktop" content="true">'
    token = os.environ.get("CLERKLET_RELEASE_PROJECT_TOKEN")
    if token:
        region = os.environ.get("CLERKLET_RELEASE_REGION")
        if region not in ("eu", "us") or not re.fullmatch(r"phc_[a-zA-Z0-9]+", token):
            raise ValueError("Use only a PostHog public project token and specify us or eu")
        tags += '<meta name="clerklet-sharing" content="true">'
        (runtime / "sharing.txt").write_text(f"{region}\n{token}\n{VERSION}\n", encoding="ascii")
    # Angular's inline critical CSS uses an onload handler blocked by the desktop CSP.
    html = index.read_text(encoding="utf-8").replace("<head>", "<head>" + tags)
    html = html.replace(' media="print" onload="this.media=\'all\'"', "")
    if " onload=" in html or "clerklet-desktop" not in html:
        raise ValueError("Check Angular index compatibility with desktop content policy")
    index.write_text(html, encoding="utf-8")
    shutil.copyfile(web / "3rdpartylicenses.txt", notices / "Angular.txt")
    shutil.copytree(BUILD / "java", runtime / "java")
    postgres(runtime, notices)
    python(runtime, notices)
    licenses(runtime, notices)
    for name in ("Start here.txt", "Notices.txt"):
        shutil.copyfile(ROOT / "deploy/standalone" / name, bundle / name)


def release() -> None:
    bundle = ROOT / "dist/standalone" / NAME
    assemble(bundle)
    archive = bundle.parent / (NAME + ".zip")
    with zipfile.ZipFile(archive, "x", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for path in sorted(bundle.rglob("*")):
            if path.is_file():
                z.write(path, path.relative_to(bundle.parent))
    archive.with_suffix(".zip.sha256").write_text(
        f"{digest(archive)}  {archive.name}\n", encoding="ascii"
    )
    print(archive)


if __name__ == "__main__":
    if len(sys.argv) == 2:
        assemble(Path(sys.argv[1]))
    else:
        release()
