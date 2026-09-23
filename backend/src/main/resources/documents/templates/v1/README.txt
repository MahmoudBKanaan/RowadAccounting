Versioned print-template assets for invoice-v1 and receipt-v1.
Retain this directory unchanged in future releases. Add a v2 directory and
new versioned template implementation for layout/font changes; never rewrite
historical snapshot_html or relabel changed assets as v1.

Almarai-Regular.ttf SHA-256:
5b5cad33c8e5922083728d271cdcda91f96ba291f1307eccc4f4ef732dc19622
Almarai-Bold.ttf SHA-256:
06401391b5b39fbcf2bc0c6a6e03faf992435e7b011183a1861737e913af8613
print.css SHA-256:
6dfb46d9ace91b8c9f5231b4432bdd32444560ea97abf652ee29b2a40920d2ec

The licensed Almarai font files and OFL.txt are bundled locally. Document
snapshot_html embeds font, CSS and selected logo bytes; no asset server or
network request is required to reproduce an existing document after restart.
