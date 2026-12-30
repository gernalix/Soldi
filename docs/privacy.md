# Privacy and optional connections

Profiles, change history, payment details, card records and original files live in the private storage of this installation. Android cloud backup is disabled. SQLite files on the device are protected by the Android application sandbox. They are not individually encrypted databases. Keep the device locked. Avoid saving full card numbers. Never store a security code, PIN or bank password.

Only a selected document or image is read. A camera app can write to a temporary capture file using a scoped permission. Old temporary captures are removed on a later launch. Attaching an existing image does not run OCR. The separate scan action uses the bundled on-device recognizer. Consider the camera app's own retention policy. Local notifications require permission on supported Android versions.

Visual search only builds its index on an explicit search. Its one-time optional TinyCLIP download comes from Hugging Face over HTTPS. This exposes ordinary request metadata such as an IP address. Queries, images and financial records are processed on the device. Images selected for comparison are not added as payment records. Temporary camera files follow the capture retention above. Model files are shared within this installation, outside the profile backup. Vectors are isolated by profile and included in that profile's backups. Ordinary browsing and name search do not use a model.

Automatic backup requires a folder grant. Keep encryption on and store recovery keys separately. Folder providers may upload files. Plain exports, exported originals and earlier copies can remain readable outside the app. A complete copy includes all current profiles and their data, including downloaded financial data. It does not transfer service credentials, authorizations, device-local backup settings or secret keys. One previous local set can be available for undo.

Live bank access requires a configured service and explicit read-only authorization for this profile. Background reading requires a second choice. An independent opt-in for balance alerts stores the minimum and fingerprints of differences privately on this device. These checks use only successful readings. The notification omits account names and amounts. Disconnect to stop it. Deleting the downloaded copy is a separate action. A voluntary push monitor can receive a success message after verified backup. No profile contents are sent with it. Treat its URL as private.

Public documentation uses the chapter URL alone. No profile, balance, key, search term or record ID is added. A browser or handler and the hosting service can observe ordinary web requests. Return to the app for the included text. No private Workflowy integration is required.

Review each export before sharing. Disabling a connection does not remove copies already saved with other providers. For technical support, check the selected Diagnostics summary and omit all private records.
