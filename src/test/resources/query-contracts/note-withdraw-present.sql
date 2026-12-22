select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select c1_0.id,c1_0.author,c1_0.back_photo_count,c1_0.fingerprint,c1_0.kind,c1_0.message,c1_0.moderation_hidden,c1_0.publish_at,c1_0.request_hash,c1_0.second_station_id,c1_0.set_label,c1_0.show_photos,c1_0.station_id from cards c1_0 where c1_0.id=? and c1_0.author=? for update of c1_0
select c1_0.id,concat(c1_0.set_label,coalesce(concat(?,c1_0.message),'')),si1_0.object_key,case when si1_0.role='front' or (si1_0.role='back' and c1_0.show_photos=true and si1_0.position>=0 and si1_0.position<c1_0.back_photo_count) then true else false end from cards c1_0 left join card_images si1_0 on si1_0.card_id=c1_0.id where c1_0.author=? and (? is null or c1_0.id=?) order by c1_0.id,case si1_0.role when 'front' then 0 when 'back' then 1 else 2 end,si1_0.position for update of c1_0,si1_0
select mc1_0.target,mc1_0.case_number from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target in (?) order by mc1_0.case_number for update of mc1_0
delete from cards where id=?
