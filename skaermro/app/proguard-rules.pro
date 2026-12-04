# Firebase, Play Services og kotlinx.serialization har deres egne regler med.
# Appen læser og skriver Firestore som almindelige Map-objekter, så der er ingen
# klasser, der skal beholdes til refleksion.

# Googles login gennem Credential Manager finder Play-tjeneste-delen ved navn.
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** {
  *;
}
