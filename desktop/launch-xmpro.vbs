Set fso = CreateObject("Scripting.FileSystemObject")
Set shell = CreateObject("WScript.Shell")

baseDir = fso.GetParentFolderName(WScript.ScriptFullName)
libDir = baseDir & "\lib"
If Not fso.FolderExists(libDir) Then
    libDir = baseDir & "\build\install\xmpro-desktop\lib"
End If

If Not fso.FolderExists(libDir) Then
    MsgBox "XMPro Desktop is not built yet. Please run build-desktop.bat first.", vbExclamation, "XMPro Desktop"
    WScript.Quit 1
End If

javaw = ""
bundledJava = baseDir & "\runtime\bin\javaw.exe"
If fso.FileExists(bundledJava) Then
    javaw = bundledJava
End If

If javaw = "" Then
    javaHome = shell.ExpandEnvironmentStrings("%JAVA_HOME%")
    If javaHome <> "%JAVA_HOME%" And javaHome <> "" Then
        candidate = javaHome & "\bin\javaw.exe"
        If fso.FileExists(candidate) Then javaw = candidate
    End If
End If

If javaw = "" Then
    adoptiumDir = "C:\Program Files\Eclipse Adoptium"
    If fso.FolderExists(adoptiumDir) Then
        For Each subFolder In fso.GetFolder(adoptiumDir).SubFolders
            candidate = subFolder.Path & "\bin\javaw.exe"
            If fso.FileExists(candidate) Then
                javaw = candidate
                Exit For
            End If
        Next
    End If
End If

If javaw = "" Then javaw = "javaw.exe"

cmd = """" & javaw & """ -Xms12m -Xmx64m -XX:+UseSerialGC -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=20 -Dfile.encoding=UTF-8 -cp """ & libDir & "\*"" teikengstudio.xmpro.desktop.MainKt"
shell.Run cmd, 0, False
