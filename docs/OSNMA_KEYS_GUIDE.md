# Galileo OSNMA — Cryptographic Keys & EUSPA Public Material Guide

This guide explains **Galileo OSNMA** (*Open Service Navigation Message Authentication*) key files, why they are required for cryptographic verification, and how to download the official public key material from **EUSPA** (*European Union Agency for the Space Programme*) / **European GNSS Service Centre (GSC)**.

> All information in this document is based strictly on **publicly available** Galileo OSNMA documentation (OSNMA SIS ICD and Receiver Guidelines).

---

## 1. Why OSNMA Key Files Are Required

Galileo OSNMA authenticates E1-B I/NAV navigation data against spoofing using a hybrid **ECDSA + TESLA** scheme:

- **Without external Root-of-Trust key material:** A spoofer could fabricate a TESLA key chain and sign a fake `DSM-KROOT` using their own private key. A receiver cannot distinguish a forged key from Galileo without an out-of-band trusted root.
- **With official EUSPA key material:** The receiver anchors every 40-bit `MACK` tag back to the official European GNSS cryptographic root.

---

## 2. The Two Official Key Material Files

### 1. ECDSA Public Key (`OSNMA_PublicKey_YYYYMMDD.xml` / `.pem`)
- Contains the active **ECDSA Public Key** (P-256 or P-521), its **Public Key ID (`PKID`)**, and validity metadata.
- **Role:** Verifies the ECDSA digital signature inside the satellite's `DSM-KROOT` message (`HKROOT`), authenticating the **TESLA Root Key ($K_{\text{ROOT}}$)** and chain parameters (`MACLT`, `KS`, `TS`).

### 2. Merkle Tree (`OSNMA_MerkleTree_YYYYMMDD.xml`)
- Contains the **Merkle Tree Root** (long-term Root of Trust) and intermediate tree hash nodes covering up to 16 public keys.
- **Role:** Enables **Over-The-Air (OTA) Public Key Renewal & Revocation** (`DSM-PKR`). When a public key is rotated or revoked, the receiver validates the new public key against the trusted Merkle Root using the broadcast Merkle authentication path.

---

## 3. End-to-End Verification Chain

1. **Merkle Tree Root (Pre-installed):** Validates any new ECDSA Public Key delivered via `DSM-PKR`.
2. **ECDSA Public Key (`PKID`):** Verifies the signature on `DSM-KROOT` broadcast in Galileo I/NAV `HKROOT` bits.
3. **TESLA Root Key ($K_{\text{ROOT}}$):** Extracted from the verified `DSM-KROOT`.
4. **TESLA Key Chain ($K_i \to K_0$):** Each subframe discloses $K_i$, whose truncated hash must match the previously verified key $K_{i-1}$.
5. **40-bit MACK Tags (`ADKD=0, 4, 12`):** Once the key is disclosed, the receiver recomputes the HMAC-SHA-256 tag over the navigation bits received before the tag's subframe and compares it with the stored `MACK` tag:
   * `ADKD=0` (ephemeris, clock and health, words 1-5) and `ADKD=4` (GST-UTC and GST-GPS time, words 6 and 10): the key of the next subframe, 30 seconds later.
   * `ADKD=12` (slow MAC): the same data as `ADKD=0`, with the key disclosed ten subframes later (330 seconds after the tag's subframe starts). That key was still secret when the data was broadcast, so a replay of the signal delayed by up to about five minutes cannot produce valid tags: a delayed signal fails or never completes this check. TRISAT confirmed the 330-second delay on field recordings (304 tags authenticated, none failed).

---

## 4. How to Download Official Keys from EUSPA / GSC

1. Visit the official **European GNSS Service Centre (GSC)** portal:  
   https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma
2. Register or sign in to the free public **GSC User Portal** to access the *OSNMA Information & Key Material* section.
3. Download both the **Public Key XML** and **Merkle Tree XML** corresponding to the date of your GNSS capture, along with the public *OSNMA SIS ICD* and *Receiver Guidelines*.
4. Use both files in TRISAT's offline SBF verifier:
   ```bash
   python -m trisat_sdr.replay_sbf path/to/recording.sbf \
     --merkle-tree path/to/OSNMA_MerkleTree.xml \
     --public-key path/to/OSNMA_PublicKey.xml
   ```
