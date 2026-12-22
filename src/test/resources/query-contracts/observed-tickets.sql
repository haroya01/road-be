select ak1_0.key_id,ak1_0.environment,ak1_0.public_key,ak1_0.registered_at,ak1_0.sign_count from attest_keys ak1_0 where ak1_0.key_id=? for update of ak1_0
delete ac1_0 from attest_challenges ac1_0 where ac1_0.challenge_hash=? and ac1_0.expires_at>?
insert into observed_grants(key_hash,granted_on,granted) values (?,?,?) as excluded(key_hash,granted_on,granted) on duplicate key update granted=(observed_grants.granted+excluded.granted)
select og1_0.granted from observed_grants og1_0 where og1_0.key_hash=? and og1_0.granted_on=?
insert into observed_tickets (expires_on,ticket_hash) values (?,?)
insert into observed_tickets (expires_on,ticket_hash) values (?,?)
insert into observed_tickets (expires_on,ticket_hash) values (?,?)
update attest_keys set sign_count=? where key_id=?
