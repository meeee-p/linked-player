@echo off
setlocal
rem Checks the music on this PC before you upload it: file and folder names, cover art and tags.
rem Opens a report in your browser. Only reads your files; nothing is renamed.
rem
rem Needs Python 3 (free): https://www.python.org/downloads/ (tick "Add python.exe to PATH"),
rem or type "winget install Python.Python.3.12" in a terminal.
rem Keep this file in the same folder as check_music_names.py and music_tags.py (or one folder
rem below them, as in the repository's tools\windows). Change LOCAL below to your Lossless folder,
rem the same one as in "Upload music.bat".

set LOCAL=D:\Music\Lossless
set REPORT=%USERPROFILE%\Documents\Music check.html

set SCRIPT=%~dp0check_music_names.py
if not exist "%SCRIPT%" set SCRIPT=%~dp0..\check_music_names.py
if not exist "%SCRIPT%" (
  echo Can't find check_music_names.py. Put it ^(and music_tags.py^) next to this file.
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

%PY% "%SCRIPT%" "%LOCAL%" --html "%REPORT%" --no-csv --open
echo.
pause
