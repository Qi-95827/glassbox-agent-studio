import type { ComponentType, ReactNode } from 'react';
import RawWorkbenchDialog from './WorkbenchDialog';

/**
 * 类型化的 `WorkbenchDialog`。
 *
 * <p>原组件仍是 `.jsx`：它把 `footer` / `onOk` / `okText` 等可选属性解构成了必填推断，`.tsx` 调用点
 * 无法通过严格模式。这里在唯一边界上声明真实的可选性（与实现里的 `footer !== null` 等判断一致）。
 */
export interface WorkbenchDialogProps {
  title: ReactNode;
  subtitle?: ReactNode;
  open: boolean;
  onCancel: () => void;
  onOk?: () => void;
  footer?: ReactNode | null;
  width?: number;
  okText?: ReactNode;
  cancelText?: ReactNode;
  confirmLoading?: boolean;
  children?: ReactNode;
}

export const WorkbenchDialog = RawWorkbenchDialog as unknown as ComponentType<WorkbenchDialogProps>;

export default WorkbenchDialog;
