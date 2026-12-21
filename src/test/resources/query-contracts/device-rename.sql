select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
update devices d1_0 set nickname=?,nickname_key=?,renamed_at=? where d1_0.id=? and (d1_0.renamed_at is null or d1_0.renamed_at<=?)
