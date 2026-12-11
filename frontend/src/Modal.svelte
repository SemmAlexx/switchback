<script lang="ts">
  import { onMount, type Snippet } from "svelte";
  let {
    title,
    close,
    children,
  }: { title: string; close: () => void; children: Snippet } = $props();
  let dialog = $state<HTMLDialogElement>();
  onMount(() => {
    dialog?.showModal();
    return () => dialog?.close();
  });
</script>

<dialog
  bind:this={dialog}
  aria-labelledby="modal-title"
  oncancel={(e) => {
    e.preventDefault();
    close();
  }}
>
  <div class="modal-heading">
    <p class="eyebrow">OWNED LOCAL WORKSPACE</p>
    <button class="icon-button" aria-label="Close dialog" onclick={close}>
      ×
    </button>
    <h2 id="modal-title">{title}</h2>
  </div>
  {@render children()}
</dialog>
