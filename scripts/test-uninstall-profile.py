"""Exercise the Inno uninstall decision with a disposable profile and a marker in place of deletion."""
import argparse
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "carb-work/installer"


def run(args):
    result = subprocess.run([str(p) for p in args], capture_output=True, timeout=90)
    if result.returncode:
        raise RuntimeError(result.stderr.decode(errors="replace")[-1000:] or result.returncode)


def check(compiler, response):
    with TemporaryDirectory(prefix="carb-uninstall-") as folder:
        workspace = Path(folder)
        profile = workspace / "profile"
        profile.mkdir()
        (profile / "settings.json").write_text("{}", encoding="ascii")
        logic = (SOURCE / "Uninstall.iss").read_text(encoding="utf-8-sig")
        logic = logic[logic.index("function ShouldRemoveCarbProfile"):logic.index("function PrepareToInstall")]
        message = next(row for row in (SOURCE / "Carb.iss").read_text(encoding="utf-8-sig").splitlines()
                       if row.startswith("english.RemoveCarbProfilePrompt=")).split(".", 1)[1]
        # Always run the OS uninstaller silently. For the two interactive paths,
        # supply a deterministic response in place of the dialog, with its real arguments.
        if response not in ("silent", "suppressed"):
            logic = logic.replace("if UninstallSilent and", "if False and") if not response.startswith("tray-") else logic
            logic = logic.replace("SuppressibleMsgBox(", "AnswerForTest(")
        config = r"""
#define CarbDataDir "@PROFILE@"
[Setup]
AppId=CarbFixture.@ID@
AppName=Carb Profile Fixture
AppVersion=1.0
DefaultDirName=@INSTALL@
OutputDir=@WORK@
OutputBaseFilename=setup
PrivilegesRequired=lowest
CreateUninstallRegKey=no
UsePreviousAppDir=no
DisableProgramGroupPage=yes
CloseApplications=no
[CustomMessages]
@MESSAGE@
[Files]
Source: "sample.txt"; DestDir: "{app}"
[Code]
procedure CloseInstalledCarb(const Executable: String);
begin
end;
procedure RemoveCarbRegistry(const Executable: String);
begin
  SaveStringToFile('@WORK@\uninstall-called', 'yes', False);
end;
procedure RemoveCarbProfile(const Executable, DataDir: String);
begin
  if DataDir <> '@PROFILE@' then RaiseException('Unexpected data directory');
  SaveStringToFile('@WORK@\cleanup-called', 'yes', False);
end;
function AnswerForTest(const Prompt: String; Typ: TMsgBoxType; Buttons, DefaultAnswer: Integer): Integer;
begin
  if (DefaultAnswer <> IDNO) or ((Buttons and MB_DEFBUTTON2) = 0) or
     (Pos('@PROFILE@', Prompt) = 0) then RaiseException('Profile safety prompt is invalid');
  SaveStringToFile('@WORK@\prompt-called', 'yes', False);
  Result := @RESPONSE@;
end;
"""
        install = workspace / "app"
        replacements = {"@PROFILE@": profile, "@INSTALL@": install, "@WORK@": workspace, "@ID@": uuid4().hex,
                        "@MESSAGE@": message, "@RESPONSE@": "IDYES" if response in ("yes", "tray-yes") else "IDNO"}
        for token, value in replacements.items():
            config = config.replace(token, str(value).replace("'", "''") if token == "@MESSAGE@" else str(value))
        script = workspace / "fixture.iss"
        script.write_text(config + logic, encoding="utf-8-sig")
        (workspace / "sample.txt").write_text("sample", encoding="ascii")
        run([compiler, "/Q", script])
        flags = ["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART"]
        run([workspace / "setup.exe", *flags])
        tray = ["/CARBWAITPID=4321"] if response.startswith("tray-") or response == "suppressed" else []
        run([install / "unins000.exe", *flags, *tray])
        if not (workspace / "uninstall-called").exists():
            raise RuntimeError("Uninstall callback missing")
        if (workspace / "cleanup-called").exists() != (response in ("yes", "tray-yes")):
            raise RuntimeError(f"Unintended cleanup decision for {response}")
        if (workspace / "prompt-called").exists() != (response not in ("silent", "suppressed")):
            raise RuntimeError(f"Unexpected prompt decision for {response}")
        print("Uninstall profile test passed:", response)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--iscc", required=True, type=Path)
    options = parser.parse_args()
    for choice in ["silent", "no", "yes", "tray-no", "tray-yes", "suppressed"]:
        check(options.iscc, choice)
