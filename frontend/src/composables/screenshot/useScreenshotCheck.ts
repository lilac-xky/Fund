/** 截图留存与并排核对：列表加载、上传校验和核对状态 */
import { computed, onMounted, ref } from 'vue'
import {
  check as fetchCheck,
  list as fetchList,
  upload as uploadShot,
} from '@/api/screenshotController'
import { CONTEXT_PATH } from '@/request'
import { ElMessage } from '@/ui/message'
import { messageOf, sizeText } from './shared'

/** 后端允许的扩展名，与 ScreenshotServiceImpl 保持一致 */
const ALLOWED_EXT = ['png', 'jpg', 'jpeg', 'webp']

/** 后端上传上限，10MB */
const MAX_BYTES = 10 * 1024 * 1024

/** 取扩展名，无扩展名返回空串 */
function extensionOf(name: string): string {
  const index = name.lastIndexOf('.')
  return index < 0 ? '' : name.slice(index + 1).toLowerCase()
}

/** 管理截图列表、上传与并排核对状态 */
export function useScreenshotCheck() {
  const loading = ref(true)
  const uploading = ref(false)
  const checking = ref(false)
  const pickedName = ref('')
  const loadError = ref('')
  const uploadError = ref('')
  const checkError = ref('')
  const imageError = ref(false)
  const shots = ref<API.ScreenshotVO[]>([])
  const current = ref<API.ScreenshotVO | null>(null)
  const check = ref<API.ScreenshotCheckVO | null>(null)

  /** 核对请求序号，连续点选时只认最后一次的响应 */
  let checkSeq = 0

  /** 图片直链，img 标签直接取字节；带 Cookie 的同源请求，不经过 JSON 封装的 request */
  const rawUrl = computed(() => {
    const fileName = current.value?.fileName
    return fileName ? `${CONTEXT_PATH}/screenshot/raw?fileName=${encodeURIComponent(fileName)}` : ''
  })

  /** 读取已留存列表并选中一张 */
  async function load(prefer?: string): Promise<void> {
    loading.value = true
    loadError.value = ''
    try {
      const result = await fetchList({ silent: true })
      shots.value = result.data ?? []
      const keep = prefer ?? current.value?.fileName
      const next =
        (keep ? shots.value.find((shot) => shot.fileName === keep) : undefined) ?? shots.value[0]
      if (next) {
        await select(next)
      } else {
        current.value = null
        check.value = null
      }
    } catch (error) {
      shots.value = []
      current.value = null
      check.value = null
      loadError.value = `截图列表读取失败：${messageOf(error)}`
    } finally {
      loading.value = false
    }
  }

  /** 选中一张截图并读取核对视图 */
  async function select(shot: API.ScreenshotVO): Promise<void> {
    const seq = ++checkSeq
    current.value = shot
    check.value = null
    checkError.value = ''
    imageError.value = false
    checking.value = true
    try {
      const result = await fetchCheck({ fileName: shot.fileName ?? '' }, { silent: true })
      // 连续点选时旧响应可能晚到，不能覆盖新选中那张的核对表
      if (seq !== checkSeq) {
        return
      }
      check.value = result.data ?? null
    } catch (error) {
      if (seq !== checkSeq) {
        return
      }
      checkError.value = `核对数据读取失败：${messageOf(error)}`
    } finally {
      if (seq === checkSeq) {
        checking.value = false
      }
    }
  }

  /** 选中文件后先做本地校验再上传 */
  async function onPick(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    // 清空 value，同一张图再选一次也能触发 change
    input.value = ''
    if (!file) {
      return
    }
    pickedName.value = file.name
    uploadError.value = ''
    const ext = extensionOf(file.name)
    if (!ALLOWED_EXT.includes(ext)) {
      uploadError.value = `只支持 png / jpg / jpeg / webp，当前是 ${ext || '无扩展名'}`
      return
    }
    if (file.size > MAX_BYTES) {
      uploadError.value = `图片不能超过 10MB，当前 ${sizeText(file.size)}`
      return
    }
    await uploadPicked(file)
  }

  /** 上传文件并刷新列表，选中刚留存的那张 */
  async function uploadPicked(file: File): Promise<void> {
    uploading.value = true
    try {
      const result = await uploadShot({}, file, { silent: true })
      const saved = result.data
      ElMessage.success(saved?.fileName ? `已留存 ${saved.fileName}` : '截图已留存')
      pickedName.value = ''
      await load(saved?.fileName)
    } catch (error) {
      uploadError.value = `上传失败：${messageOf(error)}`
    } finally {
      uploading.value = false
    }
  }

  /** 图片读不到时给出兜底文案，不显示破图 */
  function onImageError(): void {
    imageError.value = true
  }

  onMounted(() => {
    void load()
  })

  return {
    loading,
    uploading,
    checking,
    pickedName,
    loadError,
    uploadError,
    checkError,
    imageError,
    shots,
    current,
    check,
    rawUrl,
    load,
    select,
    onPick,
    onImageError,
  }
}

/** 截图核对组合式函数的公开状态与操作 */
export type ScreenshotCheckState = ReturnType<typeof useScreenshotCheck>
