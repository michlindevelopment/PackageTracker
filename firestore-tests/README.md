# Firestore rules tests

Checks that `../firestore.rules` keeps every user's data to themselves, and
that an assistant's key opens its one link document and nothing else (those
calls are plain REST, without any sign-in). Runs
against the local Firestore emulator; it never touches the real project.

Needs Node, Java and the Firebase CLI. From the repo root:

```
npm --prefix firestore-tests install
npm --prefix firestore-tests run emulator-test
```

Run it after any change to `firestore.rules`, before publishing the rules.
