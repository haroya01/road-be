select ai1_0.subject_hash,ai1_0.authorized_at,ai1_0.ciphertext,ai1_0.device,ai1_0.expires_at,ai1_0.ticket_hash from apple_identities ai1_0 where ai1_0.ticket_hash=? for update of ai1_0
insert into devices (created_at,mark,nickname,nickname_key,renamed_at,token_hash,id) values (?,?,?,?,?,?,?)
update apple_identities set authorized_at=?,ciphertext=?,device=?,expires_at=?,ticket_hash=? where subject_hash=?
