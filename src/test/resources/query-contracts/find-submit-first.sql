select ak1_0.key_id,ak1_0.environment,ak1_0.public_key,ak1_0.registered_at,ak1_0.sign_count from attest_keys ak1_0 where ak1_0.key_id=? for update of ak1_0
delete ac1_0 from attest_challenges ac1_0 where ac1_0.challenge_hash=? and ac1_0.expires_at>?
update attest_keys set sign_count=? where key_id=?
insert into finds(key_id,quest) values (?,?) as excluded(key_id,quest) on duplicate key update quest=excluded.quest
