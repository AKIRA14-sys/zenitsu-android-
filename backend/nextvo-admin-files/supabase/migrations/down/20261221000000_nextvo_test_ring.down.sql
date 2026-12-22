-- Removes the on-demand ring. Any session it created stays: a call that already rang
-- is history, and deleting history as part of a rollback would make the Call history
-- screen disagree with what the owner saw.

drop function if exists public.nextvo_test_ring(text);
