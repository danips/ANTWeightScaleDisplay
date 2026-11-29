# ANT+ Weight Scale Display

ANT+ Weight Scale Display (com.quantrity.antscaledisplay) source code.

Displays body composition readings transmitted wirelessly from ANT weight scale.

It works with built-in ANT+ chip devices (<a href="https://play.google.com/store/apps/details?id=com.dsi.ant.service.socket">ANT Radio Service</a> is required) and using ANT+ USB sticks (<a href="https://play.google.com/store/apps/details?id=com.dsi.ant.service.socket">ANT Radio Service</a> and <a href="https://play.google.com/store/apps/details?id=com.dsi.ant.usbservice">ANT USB Service</a> are required).

Compatible products:
- Tanita BF-2000 IronKids
- Tanita BC-1100F
- Tanita HD-400F
- Tanita HD-351ANT
- Tanita BC-1000
- Tanita BC-1000plus
- Tanita BC-1500
- HMM SMARTLAB FIT+
- HMM SMARTLAB FIT W
- A&D Medical UC-324ANT

NOTE: if ANT Radio Service or ANT USB Service are not available for your device in Google Play, you can try installing them from the official ANT github:
https://github.com/ant-wireless/ANT-Android-SDKs/tree/master/ANT_Android_SDK/Services

## Measurements and Garmin Connect

When the scale reports a completed non-barefoot reading, the app saves it as weight-only. It can
upload the saved reading automatically when Garmin auto-upload is enabled for that profile.

If Garmin Connect reports a sign-in or verification problem, open the user profile and select
**Verify Garmin connection**. Check your credentials and complete Garmin's verification prompt if
it appears, then save the profile. To retry a saved reading after a connection or server error,
open **History**, long-press the reading, and select **Upload to Garmin Connect**.

## Development documentation

- [Release history](CHANGELOG.md)
- [Architecture and persisted-data compatibility](docs/architecture.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)
