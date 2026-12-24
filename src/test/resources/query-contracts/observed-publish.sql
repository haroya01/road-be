delete pt1_0 from published_times pt1_0 where pt1_0.line=?
select om1_0.station,om1_0.toward,om1_0.day_kind,om1_0.minute,om1_0.grade,sum(om1_0.days) from observed_minutes om1_0 where om1_0.line=? group by om1_0.station,om1_0.toward,om1_0.day_kind,om1_0.minute,om1_0.grade
select ot1_0.station,ot1_0.toward,ot1_0.day_kind,ot1_0.measure,ot1_0.band,ot1_0.amount,sum(ot1_0.seen) from observed_tallies ot1_0 where ot1_0.line=? group by ot1_0.station,ot1_0.toward,ot1_0.day_kind,ot1_0.measure,ot1_0.band,ot1_0.amount
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
insert into published_times (days,grade,minute,line,station,toward,day_kind,position) values (?,?,?,?,?,?,?,?)
