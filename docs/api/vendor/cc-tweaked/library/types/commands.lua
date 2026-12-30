---@meta

---@class ccTweaked.commands.entityDetails
---@field name string [Namespaced ID](https://minecraft.wiki/w/Java_Edition_data_values#Entities) for this entity e.g. `minecraft:creeper`
---@field count integer?
---@field displayName string? The translated display name of the entity. This uses the server's language.
---@field health integer? The current health of the entity
---@field maxHealth integer? The maximum health of the entity
---@field tags table<string, boolean>? Mapping of [tags](https://minecraft.wiki/w/Entity_type_tag_(Java_Edition)) for this entity
---@field [string] unknown
