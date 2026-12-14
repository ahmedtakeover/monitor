# Form Monitor changes

This revision keeps the original Kotlin Activity and foreground-service architecture.

## Changes

- Added `FormStatusDetector`, which reports `OPEN` only when the final URL is `/viewform` and the HTML contains both a Google Forms `formResponse` form action and a Forms field token (`fbzx` or `entry.<number>`).
- Detects the Google Forms `/closedform` redirect and the closed-response message.
- Uses `UNKNOWN` when the page does not provide enough evidence; it does not treat a generic `formResponse` string as proof that the form is open.
- Fixed the test-audio foreground-service startup path.
- Queues speech until Android Text-to-Speech finishes initializing.
- Disconnects HTTP connections in `finally` and distinguishes HTTP/network errors from form status.
- Persists the configured URL and last definite status.
- Adds an optional boot receiver that resumes monitoring only if monitoring was enabled before reboot.
- Keeps the partial wake lock only while monitoring is active. This improves screen-off polling reliability but increases battery use.
- Added unit tests for closed, open, and ambiguous HTML examples.

## Important validation note

The supplied attendance form currently redirects to `/closedform`, so the closed-state path can be checked against the live form. The active-form HTML signature is covered by a representative test fixture, but it still needs confirmation against this exact form the next time the instructor opens it. Until that real open-page check is done, ambiguous HTML deliberately produces `UNKNOWN` rather than a potentially false `OPEN` alert.

## Build

Open the project in Android Studio and run **Build > Make Project**. The repository does not include a Gradle wrapper, and this review environment does not have the Android SDK/Gradle installation needed to produce and verify an APK here.
