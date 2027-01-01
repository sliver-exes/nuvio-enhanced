# Nuvio Engine AAR

`composeApp/libs/lib-nuvio-engine-android-*.aar` is a rebuild of
[NuvioMedia/nuvio-engine](https://github.com/NuvioMedia/nuvio-engine) by the Nuvio
authors (GPL-3.0, built on libtorrent, OpenSSL and Boost). We only change what the
patches in this folder change; the AAR still carries the upstream LICENSE and third-party
notices under `META-INF/` (NUVIO_ENGINE_LICENSE.txt, NUVIO_ENGINE_THIRD_PARTY_NOTICES.md,
LIBTORRENT/OPENSSL/BOOST/TRY_SIGNAL licenses).

Changes against upstream v0.1.7 and v0.1.9 (`0001-peer-discovery.patch`; only the user-agent context line differs, `git apply --check` passes on v0.1.9):

- `enable_outgoing_utp` false -> true, `enable_incoming_utp` set true explicitly
- `dht_bootstrap_nodes` set to router.bittorrent.com, router.utorrent.com,
  dht.transmissionbt.com, dht.libtorrent.org, dht.aelitis.com
- DHT, LSD and ut_pex (libtorrent default plugin) were already on and are unchanged

Rebuild: push a tag `engine/<upstream version>-n<N>` (workflow `engine.yml`). It publishes a
prerelease named `engine-<version>-n<N>` that is never marked latest and holds only an AAR,
so the app updater never offers it. Download the AAR, replace the old one in `composeApp/libs/`.
