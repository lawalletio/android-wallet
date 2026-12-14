//! The SHRINCS operations LaWallet needs, and nothing else: P2MR trees, sighashes and transactions are
//! built in Kotlin (io.lawallet.wallet.core.btc.P2mr). Signing state (the counter) is the caller's job:
//! it must be durably recorded before `sign` is called with it, and never used twice.

use bdk_shrincs::{PublicKey, SecretKey, Structure, SECRET_KEY_SIZE, SEED_SIZE};

uniffi::setup_scaffolding!();

#[derive(Debug, uniffi::Error)]
pub enum ShrincsError {
    Invalid { msg: String },
}

impl std::error::Error for ShrincsError {}

impl std::fmt::Display for ShrincsError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let ShrincsError::Invalid { msg } = self;
        f.write_str(msg)
    }
}

fn invalid(e: impl std::fmt::Debug) -> ShrincsError {
    ShrincsError::Invalid { msg: format!("{e:?}") }
}

#[derive(uniffi::Record)]
pub struct ShrincsKeyPair {
    /// 82 bytes: seed (48) ‖ sl_root ‖ structure ‖ sf_root.
    pub secret_key: Vec<u8>,
    /// 48 bytes: pk_seed ‖ sl_root ‖ sf_root.
    pub public_key: Vec<u8>,
}

/// A key pair from a 48-byte seed and an unbalanced stateful tree of `depth` (depth + 1 stateful signatures).
#[uniffi::export]
pub fn shrincs_keygen(seed: Vec<u8>, depth: u8) -> Result<ShrincsKeyPair, ShrincsError> {
    let seed: [u8; SEED_SIZE] = seed.try_into().map_err(|_| invalid("seed must be 48 bytes"))?;
    let (sk, pk) = bdk_shrincs::keygen(&seed, Structure::unbalanced(depth)).map_err(invalid)?;
    Ok(ShrincsKeyPair { secret_key: sk.to_bytes().to_vec(), public_key: pk.to_bytes().to_vec() })
}

/// Signs `message` with context `ctx`: statefully with `counter` when it selects a leaf, else statelessly.
#[uniffi::export]
pub fn shrincs_sign(
    message: Vec<u8>,
    ctx: Vec<u8>,
    secret_key: Vec<u8>,
    counter: Option<u64>,
) -> Result<Vec<u8>, ShrincsError> {
    let sk: [u8; SECRET_KEY_SIZE] = secret_key.try_into().map_err(|_| invalid("secret key must be 82 bytes"))?;
    let sk = SecretKey::from_bytes(sk).map_err(invalid)?;
    bdk_shrincs::sign(&message, &ctx, &sk, counter, None).map_err(invalid)
}

#[uniffi::export]
pub fn shrincs_verify(message: Vec<u8>, signature: Vec<u8>, ctx: Vec<u8>, public_key: Vec<u8>) -> bool {
    PublicKey::from_slice(&public_key)
        .map(|pk| bdk_shrincs::verify(&message, &signature, &ctx, &pk))
        .unwrap_or(false)
}

/// The exact size of the signature `shrincs_sign` makes for `counter` (None: stateless) on an unbalanced tree.
#[uniffi::export]
pub fn shrincs_signature_size(depth: u8, counter: Option<u64>) -> u32 {
    Structure::unbalanced(depth).signature_size(counter) as u32
}

/// The 66-byte x-only P-521 public key of the secret `bdk_p521` derives from `seed` (at least 32 bytes): two
/// SHA-512 tagged hashes, 1024 bits, reduced mod n, so the key is uniform over the whole curve.
#[uniffi::export]
pub fn p521_public_key(seed: Vec<u8>) -> Result<Vec<u8>, ShrincsError> {
    if seed.len() < 32 {
        return Err(invalid("seed must have at least 32 bytes"));
    }
    Ok(bdk_p521::SecretKey::from_seed(&seed).public_key().to_bytes().to_vec())
}
