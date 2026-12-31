# GitHub preview releases
Update the version in телефон/build.gradle.kts and RELEASE-NOTES.md. Commit and push clean source, build/sign locally using scripts/release.sh with the existing private signer config, and publish:

`python scripts/publish.py --repo 8Dionysus/Artifacts --tag v0.2 --title 'Artifacts 0.2' --notes RELEASE-NOTES.md --asset dist/Artifacts-0.2-arm64.apk --apk-cert 9007f85087be9f080488938e5ec2baa0ad31140555ff1b7dada957beb1e36e44 --publish`

Replace the version and path with the new release. Without --publish, verifies locally. With --publish, verifies the signing pin and produces a SHA-verified GitHub preview. Never upload the key; source-only CI can build unsigned.
