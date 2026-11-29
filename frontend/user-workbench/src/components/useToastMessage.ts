import { useToast as useToastImpl } from './ToastProvider';

/**
 * 类型化的事件提示通道。
 *
 * <p>`ToastProvider.jsx` 的 context 是纯 JS，`createContext(null)` 让 TS 只能推断出 `never`；
 * 迁移到 `.tsx` 的组件在这个唯一边界上声明一次形状，避免每处调用点各自断言。
 */
export interface ToastApi {
  success: (message: string) => void;
  error: (message: string) => void;
  warning: (message: string) => void;
  info: (message: string) => void;
}

export const useToastMessage = useToastImpl as unknown as () => ToastApi;
