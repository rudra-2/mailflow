!macro customInstall
  WriteRegStr SHCTX "Software\RegisteredApplications" "FastOwlMail" "Software\Clients\Mail\FastOwlMail\Capabilities"

  WriteRegStr SHCTX "Software\Clients\Mail\FastOwlMail" "" "Fast Owl Mail"
  WriteRegStr SHCTX "Software\Clients\Mail\FastOwlMail\Capabilities" "ApplicationName" "Fast Owl Mail"
  WriteRegStr SHCTX "Software\Clients\Mail\FastOwlMail\Capabilities" "ApplicationDescription" "A self-hosted, unified webmail client."
  WriteRegStr SHCTX "Software\Clients\Mail\FastOwlMail\Capabilities\URLAssociations" "mailto" "FastOwlMail.mailto"

  WriteRegStr SHCTX "Software\Classes\FastOwlMail.mailto" "" "URL:Fast Owl Mail MailTo Protocol"
  WriteRegStr SHCTX "Software\Classes\FastOwlMail.mailto" "URL Protocol" ""
  WriteRegStr SHCTX "Software\Classes\FastOwlMail.mailto\DefaultIcon" "" "$INSTDIR\Fast Owl Mail.exe,0"
  WriteRegStr SHCTX "Software\Classes\FastOwlMail.mailto\shell\open\command" "" '"$INSTDIR\Fast Owl Mail.exe" "%1"'
!macroend

!macro customUnInstall
  DeleteRegValue SHCTX "Software\RegisteredApplications" "FastOwlMail"
  DeleteRegKey SHCTX "Software\Clients\Mail\FastOwlMail"
  DeleteRegKey SHCTX "Software\Classes\FastOwlMail.mailto"
!macroend
