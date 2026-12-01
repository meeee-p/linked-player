@echo off
setlocal
rem Upload music: makes the server's Lossless folder match the one on this PC.
rem Only new or changed files are sent. Files you deleted or renamed on the PC are removed
rem from the server (so renamed folders don't end up there twice). You see a preview first.
rem
rem Needs WinSCP (free, https://winscp.net). One time: open WinSCP, Tools -> Import Sites ->
rem FileZilla (or add the server by hand), and save the site as "Music server" with its password
rem (or a key). Then change the two folders below and double-click this file.
rem Windows' own leftovers (desktop.ini, Thumbs.db) never go to the server.

set SITE=Music server
set LOCAL=D:\Music\Lossless
set REMOTE=/home/YOU/Music/Lossless
set WINSCP=%ProgramFiles(x86)%\WinSCP\WinSCP.com
if not exist "%WINSCP%" set WINSCP=%ProgramFiles%\WinSCP\WinSCP.com
if not exist "%WINSCP%" set WINSCP=%LOCALAPPDATA%\Programs\WinSCP\WinSCP.com
if not exist "%WINSCP%" (
  echo WinSCP isn't installed. Get it from https://winscp.net and try again.
  pause
  exit /b 1
)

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
