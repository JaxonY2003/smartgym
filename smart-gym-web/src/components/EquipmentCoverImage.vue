<script setup lang="ts">
import CatalogCoverImage from './CatalogCoverImage.vue'
defineProps<{ equipmentId: number; name: string; coverAssetId?: number | null; coverUrl?: string | null; coverUrlExpiresAt?: string | null }>()
</script>
<template><CatalogCoverImage catalog="EQUIPMENT" :item-id="equipmentId" :name="name" :cover-asset-id="coverAssetId" :cover-url="coverUrl" :cover-url-expires-at="coverUrlExpiresAt" /></template>
