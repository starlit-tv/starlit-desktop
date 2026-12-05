# Episode calendar

Open **Library → Calendar** to view episodes of series saved in the active profile’s selected library. The Month view shows the number of episodes scheduled for each day; select a date to list them. Agenda lists releases from the previous seven days through the next 120 days. Select an episode to open its series details.

Release dates come from the installed metadata providers, including Starlit’s existing metadata fallback. Date-only values stay on the supplied date. Timestamped releases use your device’s local time zone. Unknown dates are omitted, and schedules may change or be incomplete. An episode listed here is not a guarantee of stream availability.

The calendar checks up to 150 saved series, excludes paused/dropped Simkl entries and applies the active profile’s existing kids-content filter. It reuses Starlit’s library and metadata repository, with bounded parallel requests and an in-memory cache for the open profile. Refresh retries failed schedules; successfully retrieved entries remain available if another request fails.

The calendar does not introduce an account sync API, background notifications or new permissions. It does not import unsaved viewing history. The upstream calendar architecture and date/refresh concepts are adapted from [NuvioMobile #2889](https://github.com/NuvioMedia/NuvioMobile/pull/2889), under the existing GPL-3.0 license.
