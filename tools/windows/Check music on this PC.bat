@echo off
rem Easier: "Music Tools.bat" does this (and the other music jobs) in one window.
setlocal
rem Checks the music on this PC before you upload it: file and folder names, cover art and tags.
rem Opens the result in your browser, with buttons to rename files and folders and fix tags
rem (each change can be undone, and is listed in Documents\Music check changes.txt).
rem Leave the black window open while you use the buttons; close it when you're done.
rem
rem Needs Python 3 (free): https://www.python.org/downloads/ (tick "Add python.exe to PATH"),
rem or type "winget install Python.Python.3.12" in a terminal. The first time, this also installs
rem the free "mutagen" package, which the tag fixes use.
rem Keep this file in the same folder as check_music_names.py, music_fix.py and music_tags.py (or one
rem folder below them, as in the repository's tools\windows). Change LOCAL below to your Lossless
rem folder, the same one as in "Upload music.bat".

set LOCAL=D:\Music\Lossless
set LOG=%USERPROFILE%\Documents\Music check changes.txt

set HERE=%~dp0
if not exist "%HERE%check_music_names.py" set HERE=%~dp0..\
if not exist "%HERE%check_music_names.py" (
  echo Can't find check_music_names.py. Put it, music_fix.py and music_tags.py next to this file.
  pause
  exit /b 1
)
if not exist "%HERE%music_fix.py" (
  echo Can't find music_fix.py. Put it next to check_music_names.py.
  pause
  exit /b 1
)
if not exist "%LOCAL%" (
  echo Can't find the folder %LOCAL%
  echo Open this file in Notepad and set LOCAL to your Lossless folder.
  pause
  exit /b 1
)
set PY=py -3
where py >nul 2>nul || set PY=python
%PY% --version >nul 2>nul || (
  echo Python isn't installed. Get it from https://www.python.org/downloads/ and try again.
  pause
  exit /b 1
)
%PY% -c "import mutagen" >nul 2>nul || (
  echo Installing mutagen ^(used to fix tags^)...
  %PY% -m pip install --user --quiet mutagen
)

%PY% "%HERE%check_music_names.py" "%LOCAL%" --serve --log "%LOG%"
echo.
pause
