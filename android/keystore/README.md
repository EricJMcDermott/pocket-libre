# Release signing (personal / test)

This keystore is for local personal builds only. It is gitignored.

To keep update eligibility across reinstalls, back up `pocketlibre-release.jks`
and `keystore.properties` somewhere safe offline. Never commit these files.

If you lose the keystore, Android will require uninstalling before installing a
build signed with a new key (library data is removed on uninstall).
