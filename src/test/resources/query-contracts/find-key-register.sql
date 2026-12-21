delete ac1_0 from attest_challenges ac1_0 where ac1_0.challenge_hash=? and ac1_0.expires_at>?
insert into attest_keys(key_id,public_key,sign_count,environment,registered_at) values (?,?,0,?,?) as excluded(key_id,public_key,sign_count,environment,registered_at) on duplicate key update key_id=excluded.key_id
select ak1_0.key_id,ak1_0.environment,ak1_0.public_key,ak1_0.registered_at,ak1_0.sign_count from attest_keys ak1_0 where ak1_0.key_id=?
