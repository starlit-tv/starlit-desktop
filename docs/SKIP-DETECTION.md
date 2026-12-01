# Episode skip detection

The player combines supported title and anime timestamp services with chapters from the active media file. Provider coverage varies by episode and edition; a missing timestamp does not imply that an episode has no opening or ending.

- Use the media duration when querying duration-aware services and reject incompatible results.
- Keep alternative provider candidates until file-specific validation. Valid embedded chapters take precedence.
- Cache complete lookups for up to 30 minutes and incomplete results for 30 seconds; failed lookups are not cached. Transient request failures receive one bounded retry.
- Resolve anime identifiers and episode numbering before requesting timestamps. Ambiguous season mappings are not guessed.
- Publish provider candidates independently, but wait for the lookup to settle before automatic provider-based skips.
- Resolve an open-ended credit marker only when the release duration matches and an explicit preview boundary supplies the end. Never skip an unknown tail. The external-player lookup does not assume a media duration.

These rules complement local media detection. They do not guarantee coverage for episodes without reliable provider timestamps or identifiable chapters.
