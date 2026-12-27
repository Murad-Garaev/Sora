import * as SelectPrimitive from "@radix-ui/react-select";
import { type ReactNode, useEffect, useRef } from "react";
import { BrandIcon } from "../features/shared/BrandAssets";
import { useWorkbenchStore } from "../stores/workbenchStore";

export interface SelectOption {
  value: string;
  label: string;
  leading?: ReactNode;
  disabled?: boolean;
}

export function Select({
  value,
  onValueChange,
  options,
  placeholder,
  ariaLabel,
  size = "md",
  disabled = false,
  className = "",
}: {
  value: string;
  onValueChange: (value: string) => void;
  options: SelectOption[];
  placeholder?: string;
  ariaLabel?: string;
  size?: "sm" | "md";
  disabled?: boolean;
  className?: string;
}) {
  const pushedRef = useRef(false);

  const handleOpenChange = (open: boolean) => {
    if (open && !pushedRef.current) {
      pushedRef.current = true;
      useWorkbenchStore.getState().pushOverlay();
    } else if (!open && pushedRef.current) {
      pushedRef.current = false;
      useWorkbenchStore.getState().popOverlay();
    }
  };

  useEffect(() => {
    return () => {
      if (pushedRef.current) {
        pushedRef.current = false;
        useWorkbenchStore.getState().popOverlay();
      }
    };
  }, []);

  const triggerSize =
    size === "sm" ? "h-7 px-2.5 text-[12px] rounded-[7px]" : "h-9 px-3 text-[13.5px] rounded-[8px]";
  const selectedOption = options.find((opt) => opt.value === value);

  return (
    <SelectPrimitive.Root
      value={value}
      disabled={disabled}
      onValueChange={onValueChange}
      onOpenChange={handleOpenChange}
    >
      <SelectPrimitive.Trigger
        aria-label={ariaLabel}
        className={`inline-flex items-center justify-between gap-2 whitespace-nowrap transition-[background-color,border-color] duration-150 hover:bg-[var(--pi-hover)] disabled:cursor-not-allowed disabled:opacity-50 ${triggerSize} ${className}`}
        style={{
          background: size === "sm" ? "transparent" : "var(--pi-input-bg)",
          border: size === "sm" ? "1px solid transparent" : "1px solid var(--pi-border-subtle)",
          boxShadow: size === "sm" ? undefined : "var(--pi-input-shadow)",
          color: "var(--pi-ink)",
        }}
      >
        <span className="flex min-w-0 flex-1 items-center gap-2 truncate text-left">
          {selectedOption?.leading}
          <span className="min-w-0 truncate">
            <SelectPrimitive.Value placeholder={placeholder} />
          </span>
        </span>
        <SelectPrimitive.Icon>
          <BrandIcon name="navigation/chevron_down" size={13} style={{ color: "var(--pi-ink-tertiary)" }} />
        </SelectPrimitive.Icon>
      </SelectPrimitive.Trigger>

      <SelectPrimitive.Portal>
        <SelectPrimitive.Content
          position="popper"
          sideOffset={6}
          className="pi-popover pi-popover-anim z-50 min-w-[var(--radix-select-trigger-width)] max-h-[260px] overflow-hidden p-1"
        >
          <SelectPrimitive.Viewport className="max-h-[250px] overflow-y-auto">
            {options.map((opt) => (
              <SelectPrimitive.Item
                key={opt.value}
                value={opt.value}
                disabled={opt.disabled}
                className="relative flex cursor-pointer items-center justify-between gap-2 rounded-[8px] px-2.5 py-1.5 text-[13px] outline-none select-none data-[disabled]:opacity-40 data-[highlighted]:bg-[var(--pi-hover)]"
                style={{ color: "var(--pi-ink)" }}
              >
                <span className="flex min-w-0 flex-1 items-center gap-2">
                  {opt.leading}
                  <SelectPrimitive.ItemText>{opt.label}</SelectPrimitive.ItemText>
                </span>
                <SelectPrimitive.ItemIndicator>
                  <BrandIcon name="status/confirm" size={14} style={{ color: "var(--pi-accent)" }} />
                </SelectPrimitive.ItemIndicator>
              </SelectPrimitive.Item>
            ))}
          </SelectPrimitive.Viewport>
        </SelectPrimitive.Content>
      </SelectPrimitive.Portal>
    </SelectPrimitive.Root>
  );
}
