-- Gazette spreadsheets are now sent as plain .xlsx files (ADR-0014, deed-poll-documentation): GOV.UK Notify refuses an
-- open-password workbook, and its download link, email confirmation and expiry are the protection. A new file row
-- therefore has a null file_password, so V60's check goes. The column stays, nullable and unused: no drop and no
-- UPDATE, because the deletion fence's deferred trigger refuses an UPDATE of a fenced case.
alter table deedpoll_gazette_request_file_content drop constraint deedpoll_gazette_request_file_content_password_check;
