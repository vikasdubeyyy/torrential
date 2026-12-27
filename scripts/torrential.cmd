@echo off
rem Starts Torrential. This is what Windows runs for a magnet link or .torrent file once
rem Preferences has registered it, so it takes the link as its first argument.
rem Until there is an installer, this starts the app through Maven, which takes a few seconds.
setlocal
set "MVN=%USERPROFILE%\tools\apache-maven-3.9.9\bin\mvn.cmd"
if not exist "%MVN%" set "MVN=mvn"
cd /d "%~dp0.."
start "" /b "%MVN%" -o -q -pl torrential-gui javafx:run "-Djavafx.args=%*"
