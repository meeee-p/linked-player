@echo off
rem Easier: "Music Tools.bat" does this (and the other music jobs) in one window.
rem Checks the music you just uploaded. Double-click after FileZilla finishes.
rem Change "you@your-server" to what you use in FileZilla (user name @ server address).
set SERVER=you@your-server
echo Checking new music on %SERVER%...
echo.
ssh %SERVER% "~/linked-player-tools/check-music"
echo.
pause
