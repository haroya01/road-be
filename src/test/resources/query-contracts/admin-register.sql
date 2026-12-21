select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=? for update of o1_0
select ac1_0.credential_id,ac1_0.attestation,ac1_0.backed_up,ac1_0.backup_eligible,ac1_0.client_data,ac1_0.created_at,ac1_0.generation,ac1_0.public_key,ac1_0.signature_count,ac1_0.transports,ac1_0.used_at from admin_credentials ac1_0 where ac1_0.credential_id=?
insert into admin_credentials (attestation,backed_up,backup_eligible,client_data,created_at,generation,public_key,signature_count,transports,used_at,credential_id) values (?,?,?,?,?,?,?,?,?,?,?)
insert into admin_audit (action,occurred_at,operator_id,outcome,previous_result,reason,target_ref,operation_id) values (?,?,?,?,?,?,?,?)
