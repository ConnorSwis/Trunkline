-- Completes the Java `trunkline` global: a Java API can only expose functions, so the
-- `trunkline.crypto` and `trunkline.secure` tables are attached here, when the computer starts.
if trunkline and not trunkline.crypto then
    trunkline.crypto = trunkline.cryptoApi()
end
if trunkline and not trunkline.secure then
    trunkline.secure = trunkline.secureApi()
end
