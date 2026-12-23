# Screen tests

Run `./gradlew :app:testDebugUnitTest`. Roborazzi records the screens under
`app/build/scratch/roborazzi/` for visual review. Interaction and state assertions
run independently of image review. The host renderer uses the same verified SDK source as Android.
