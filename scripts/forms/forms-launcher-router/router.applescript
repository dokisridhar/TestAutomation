-- Forms Launcher Router: default handler for jnlps:// and jnlp:// links on macOS.
-- Reads ~/Library/Application Support/FormsLauncher/mode ("openwebstart" or "java8", default openwebstart),
-- written by the test framework (FormsLaunchMode), and opens the link with that Java Web Start runtime.
on open location theURL
	set modeFile to (POSIX path of (path to home folder)) & "Library/Application Support/FormsLauncher/mode"
	set theMode to "openwebstart"
	try
		set theMode to do shell script "tr -d '[:space:]' < " & quoted form of modeFile
	end try
	if theMode is "java8" then
		set httpURL to theURL
		if theURL starts with "jnlps:" then
			set httpURL to "https:" & (text 7 thru -1 of theURL)
		else if theURL starts with "jnlp:" then
			set httpURL to "http:" & (text 6 thru -1 of theURL)
		end if
		set javaws to "/Library/Internet Plug-Ins/JavaAppletPlugin.plugin/Contents/Home/bin/javaws"
		do shell script "mkdir -p \"$HOME/Library/Logs/FormsJava8\"; nohup " & quoted form of javaws & " -verbose " & quoted form of httpURL & " > \"$HOME/Library/Logs/FormsJava8/javaws.log\" 2>&1 &"
	else
		do shell script "open -a '/Applications/OpenWebStart/OpenWebStart javaws.app' " & quoted form of theURL
	end if
end open location
on run
	display dialog "Forms Launcher Router: set it as the handler for jnlps links. Mode is chosen by forms.launcher.mode." buttons {"OK"}
end run
