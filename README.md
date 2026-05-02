# LexiTrack

LexiTrack is a privacy-first Android application designed to help users actively expand their vocabulary. Instead of just memorizing flashcards, LexiTrack encourages you to seamlessly integrate new words into your daily life—whether through typing or speech.

## Features

- **Active Vocabulary Tracking**: Set daily target words and let the app automatically detect when you use them in your text conversations.
- **Speech Integration**: Manually log when you successfully use your target words in verbal communication.
- **Cloud Sync & Streaks**: Powered by Supabase, your progress, streaks, and target words are securely synced across your devices.
- **Privacy-First Architecture**: The application utilizes an Android Accessibility Service to locally analyze text against your target words. It explicitly ignores sensitive fields (such as passwords, pins, and banking applications). Full message contents are **never** stored locally or transmitted over the network.

## Architecture & Tech Stack

- **Platform**: Android (Kotlin, Jetpack Compose)
- **Backend**: Supabase (PostgreSQL, Authentication)
- **Concurrency**: Kotlin Coroutines
- **Local Storage**: SharedPreferences for immediate offline persistence

## Setup and Installation

1. Clone the repository.
2. Open the project in Android Studio.
3. Configure your Supabase credentials in the project configuration.
4. Build and run the app on your emulator or physical device.
5. Navigate to your device's Accessibility Settings and enable the LexiTrack service to begin tracking.

## Continuous Integration (CI)

This repository is configured with GitHub Actions. On every push to the `main` branch, the CI pipeline will automatically compile the code and build an APK package that can be downloaded from the Actions tab.

## License

This project is licensed under the MIT License.
