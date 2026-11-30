# Aquagenda support

Support is given by e-mail. No support address is stored in this repository: a distributor supplies its
own through `AQUALOG_SUPPORT_EMAIL` before release (see [deployment](deployment.md)). The value is a
plain address, without `mailto:`.

In the app, More → Help → Support shows the address and a button that opens the user's e-mail app on a
message to it. The subject is pre-filled with the app's name and version; the body is left empty, and
nothing about the user's Aquariums is added. The address stays written in the dialog, selectable, so it
can be read or copied when no e-mail app is installed.

A build without an address says that support is unavailable instead of opening an invented destination.
Local data and portable export remain usable without support.

The same address must appear on the hosted legal pages and on the Google Play listing.
