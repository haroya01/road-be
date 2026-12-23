select ot1_0.toward,ot1_0.day_kind,ot1_0.service_day,ot1_0.minute,ot1_0.grade,ot1_0.basis from observed_times ot1_0 where ot1_0.line=? and ot1_0.station=? order by ot1_0.day_kind,ot1_0.toward,ot1_0.service_day,ot1_0.minute
select ol1_0.line,ol1_0.opened_at from open_lines ol1_0 where ol1_0.line=?
