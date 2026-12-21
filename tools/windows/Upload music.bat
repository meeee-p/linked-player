@echo off
rem Easier: "Music Tools.bat" does this (and the other music jobs) in one window.
setlocal
rem Upload music: makes the server's Lossless folder match the one on this PC.
rem Only new or changed files are sent. Files you deleted or renamed on the PC are removed
rem from the server (so renamed folders don't end up there twice). You see a preview first.
rem
rem Needs WinSCP (free, https://winscp.net). One time: open WinSCP, Tools -> Import Sites ->
rem FileZilla (or add the server by hand), and save the site as "Music server" with its password
rem (or a key). Then change the two folders below and double-click this file.
rem Windows' own leftovers (desktop.ini, Thumbs.db) never go to the server.
rem
rem Volume leveling: with REPLAYGAIN=yes, songs without ReplayGain tags get them first (rsgain,
rem free, https://github.com/complexlogic/rsgain/releases: the Windows zip; put rsgain.exe next
rem to this file or anywhere on PATH). The tags only say how loud each song is; the sound isn't
rem changed. Navidrome reads them and the apps use them when Volume leveling is on. Songs that
rem get tags count as changed, so the first time they all go up again (once).

set SITE=Music server
set LOCAL=D:\Music\Lossless
set REMOTE=/home/YOU/Music/Lossless
set REPLAYGAIN=yes
set WINSCP=%ProgramFiles(x86)%\WinSCP\WinSCP.com
if not exist "%WINSCP%" set WINSCP=%ProgramFiles%\WinSCP\WinSCP.com
if not exist "%WINSCP%" set WINSCP=%LOCALAPPDATA%\Programs\WinSCP\WinSCP.com
if not exist "%WINSCP%" (
  echo WinSCP isn't installed. Get it from https://winscp.net and try again.
  pause
  exit /b 1
)

if /i not "%REPLAYGAIN%"=="yes" goto compare
set RSGAIN=
for %%R in (rsgain.exe) do set RSGAIN=%%~$PATH:R
if exist "%~dp0rsgain.exe" set RSGAIN=%~dp0rsgain.exe
if defined RSGAIN goto tag
echo Volume leveling tags are switched on, but rsgain isn't here.
echo Get the Windows zip from https://github.com/complexlogic/rsgain/releases and put
echo rsgain.exe next to this file. Or set REPLAYGAIN=no at the top of this file.
echo.
set /p SKIP=Upload without adding them this time? (y/n) 
if /i "%SKIP%"=="y" goto compare
pause
exit /b 1

:tag
echo Adding volume leveling tags to songs that don't have them yet...
"%RSGAIN%" easy -S -m 4 "%LOCAL%"
if errorlevel 1 (
  echo.
  echo rsgain stopped with a problem (see above^). Nothing was uploaded.
  pause
  exit /b 1
)
echo.

:compare
echo What would change on the server (nothing is copied yet):
echo.
"%WINSCP%" /command "open ""%SITE%""" "synchronize remote -delete -criteria=time,size -filemask=""|desktop.ini; Thumbs.db; *.tmp; .*"" -preview ""%LOCAL%"" ""%REMOTE%""" "exit"
if errorlevel 1 (
  echo.
  echo Couldn't connect or compare. Check the site name and the two folders at the top of this file.
  pause
  exit /b 1
)
echo.
set /p GO=Go ahead with these changes? (y/n) 
if /i not "%GO%"=="y" (
  echo Nothing was changed.
  pause
  exit /b 0
)
echo.
"%WINSCP%" /command "open ""%SITE%""" "synchronize remote -delete -criteria=time,size -filemask=""|desktop.ini; Thumbs.db; *.tmp; .*"" ""%LOCAL%"" ""%REMOTE%""" "exit"
echo.
if errorlevel 1 (echo Something went wrong; run it again to finish.) else (echo Done. The server will check the new music's file names in about a minute.)
pause
