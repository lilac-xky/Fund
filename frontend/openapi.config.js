import { generateService } from '@umijs/openapi';
import path from 'path';

generateService({
  requestLibPath: "import request from '@/request';",
  schemaPath: path.resolve(process.cwd(), 'openapi.json'),
  serversPath: './src',
});
