# Security

## How Audridge is exposed

The TV app runs a web server on port 8787 (phone pages, audio WebSocket and remote control) and a TCP audio server on port 5004. These servers have no login: anyone on the same local network can open the listener page and control the TV with the browser remote once it is paired.

The TV also answers `/api/hello` (its name and that it runs Audridge) to any web page, so the Audridge website can find it when a phone searches the Wi‑Fi.

- Use Audridge only on a network you trust, such as your home Wi-Fi.
- Never forward ports 8787 or 5004 on your router or expose them to the internet.
- Stop the bridge on the TV when you aren't using it.

## Reporting a vulnerability

Please don't open a public issue for security problems. Use GitHub's private vulnerability reporting (the **Report a vulnerability** button on the repository's Security tab). Include the Audridge version, your TV model and the steps to reproduce. You'll get a reply as soon as possible.
