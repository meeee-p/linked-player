@echo off
setlocal
rem Music Tools: one window to check and fix your music, add volume leveling tags, upload it to
rem the server and check it there, and make a music player's SD card match the server.
rem Double-click this file; after that you can use the desktop shortcut it offers (Settings -> Add to desktop).
rem
rem Needs Python 3 (free): https://www.python.org/downloads/ (tick "Add python.exe to PATH"),
rem or type "winget install Python.Python.3.12" in a terminal. Uploading needs WinSCP and volume
rem tags need rsgain: the window's Settings page says what's missing and where to get it.
rem Keep this file next to music_tools.py, sd_card.py, check_music_names.py, music_fix.py and
rem music_tags.py (or one folder below them, as in the repository's tools\windows).

set HERE=%~dp0
if not exist "%HERE%music_tools.py" set HERE=%~dp0..\
if not exist "%HERE%music_tools.py" (
  echo Can't find music_tools.py. Put it next to this file, with check_music_names.py,
  echo music_fix.py and music_tags.py.
  pause
  exit /b 1
)
set PY=py -3
set PYW=pyw -3
where py >nul 2>nul || (set PY=python& set PYW=pythonw)
%PY% --version >nul 2>nul || (
  echo Python isn't installed. Get it from https://www.python.org/downloads/ and try again.
  pause
  exit /b 1
)
%PY% -c "import mutagen" >nul 2>nul || (
  echo Installing mutagen ^(used to fix tags^)...
  %PY% -m pip install --user --quiet mutagen
)
start "" %PYW% "%HERE%music_tools.py"
