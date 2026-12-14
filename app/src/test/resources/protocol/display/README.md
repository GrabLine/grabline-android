# Display units

`units.json` fixes how both apps write byte counts and speeds, so a PC download shows the same text in GrabLine on the PC and on the phone.

- Sizes: 1024-based units (B, KB, MB, GB, TB). Bytes as a whole number, every larger unit with one decimal: `6.9 GB`.
- Speeds: `B/s` whole, `KB/s` with one decimal, `MB/s` with two: `3.50 MB/s`.
- Rounding is half-even on the exact value (`1280` bytes is `1.2 KB`), and the decimal mark is always `.`.

The PC formatters (`app/ui/format.py` `human_bytes`, `app/ui/motion.py` `fmt_speed`) are the reference. The desktop test `app/tests/test_display_units.py` and the Android test `ByteTextTest` both check every row. Change the table only together with the PC formatters, and copy it to the Android repository (`./gradlew syncProtocolFixtures`) in the same change.
